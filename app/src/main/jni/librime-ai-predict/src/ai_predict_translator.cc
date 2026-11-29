#include "ai_predict_translator.h"

#include "ai_predict_store.h"
#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/schema.h>
#include <rime/segmentation.h>
#include <rime/translation.h>

namespace rime {

namespace {
constexpr const char* kAiPredictionOption = "ai_prediction";
constexpr const char* kSegmentTag = "ai_prediction";
constexpr const char* kCandidateType = "ai_prediction";
}  // namespace

AiPredictTranslator::AiPredictTranslator(const Ticket& ticket)
    : Translator(ticket) {
  if (auto* schema = ticket.schema) {
    int value = 0;
    if (schema->config()->GetInt("ai_predictor/max_candidates", &value)) {
      max_candidates_ = value;
    }
  }
}

an<Translation> AiPredictTranslator::Query(const string& input,
                                           const Segment& segment) {
  if (!engine_ || !segment.HasTag(kSegmentTag)) {
    return nullptr;
  }
  auto* ctx = engine_->context();
  // 开关是这里唯一的权威：缓存里的候选可能来自开关打开期间，关闭后
  // 仍留着旧 key。不查 option，用户关掉开关也照样会看到 AI 候选。
  if (!ctx || !ctx->get_option(kAiPredictionOption) ||
      ctx->commit_history().empty()) {
    return nullptr;
  }
  // Same key derivation as AiPredictor: the text the prediction was made for
  // is the latest commit record, and the segment only exists for that key.
  auto candidates =
      AiPredictStore::Instance().Get(ctx->commit_history().back().text);
  if (candidates.empty()) {
    return nullptr;
  }

  auto translation = New<FifoTranslation>();
  size_t end = segment.end;
  int count = 0;
  for (const auto& text : candidates) {
    // Check the limit before appending, not after.
    if (max_candidates_ > 0 && count >= max_candidates_) {
      break;
    }
    translation->Append(New<SimpleCandidate>(kCandidateType, end, end, text));
    ++count;
  }
  return translation;
}

AiPredictTranslatorComponent::~AiPredictTranslatorComponent() {}

AiPredictTranslator* AiPredictTranslatorComponent::Create(
    const Ticket& ticket) {
  return new AiPredictTranslator(ticket);
}

}  // namespace rime
