#include "ai_predictor.h"

#include "ai_predict_store.h"
#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>
#include <rime/schema.h>
#include <rime/segmentation.h>

namespace rime {

namespace {
constexpr const char* kAiPredictionOption = "ai_prediction";
constexpr const char* kSegmentTag = "ai_prediction";
constexpr const char* kCandidateType = "ai_prediction";
// 本地 N-gram 联想（librime-predict）挂的 tag。它会在上屏后抢先占一个
// 空区间 segment，AI 结果回来时 composition 已非空；不替换掉它，AI 候选
// 永远没有落脚点。
constexpr const char* kLocalPredictionTag = "prediction";
}  // namespace

AiPredictor::AiPredictor(const Ticket& ticket) : Processor(ticket) {
  if (auto* schema = ticket.schema) {
    auto* config = schema->config();
    int value = 0;
    if (config->GetInt("ai_predictor/max_iterations", &value)) {
      max_iterations_ = value;
    }
  }
  // 候选条数由 AiPredictTranslator 负责（它才是真正往候选栏塞词的地方），
  // predictor 只决定要不要挂 segment，读这个值只会造成两处配置的错觉。
  LOG(INFO) << "AiPredictor: max_iterations=" << max_iterations_;

  if (auto* context = engine_ ? engine_->context() : nullptr) {
    select_connection_ = context->select_notifier().connect(
        [this](Context* ctx) { OnSelect(ctx); });
    context_update_connection_ = context->update_notifier().connect(
        [this](Context* ctx) { OnContextUpdate(ctx); });
  }
}

AiPredictor::~AiPredictor() {
  select_connection_.disconnect();
  context_update_connection_.disconnect();
}

ProcessResult AiPredictor::ProcessKeyEvent(const KeyEvent& key_event) {
  if (!engine_) {
    return kNoop;
  }
  auto keycode = key_event.keycode();
  if (keycode == XK_BackSpace || keycode == XK_Escape) {
    last_action_ = kDelete;
    iteration_counter_ = 0;
    auto* ctx = engine_->context();
    if (!ctx) {
      return kNoop;
    }
    if (!ctx->composition().empty() &&
        ctx->composition().back().HasTag(kSegmentTag)) {
      // Consume the key: the AI prediction is the only thing on screen.
      self_updating_ = true;
      ctx->Clear();
      self_updating_ = false;
      return kAccepted;
    }
    return kNoop;
  }
  last_action_ = kUnspecified;
  return kNoop;
}

void AiPredictor::OnSelect(Context* ctx) {
  last_action_ = kSelect;
}

void AiPredictor::OnContextUpdate(Context* ctx) {
  if (self_updating_ || !ctx ||
      !ctx->get_option(kAiPredictionOption) || ctx->commit_history().empty()) {
    return;
  }
  // 读一次即消费：Backspace/Escape 之后紧接着的那次更新不该再挂联想。
  // 放在 composition 判断之前，避免组词中被拦下后状态残留到下一次。
  if (last_action_ == kDelete) {
    last_action_ = kUnspecified;
    return;
  }
  auto& composition = ctx->composition();
  // 只有「本地联想刚占下的那个空区间 segment」可以被 AI 结果顶替；
  // 用户真正在组词（任何带输入区间的 segment）时一律不介入。
  if (!composition.empty()) {
    const auto& tail = composition.back();
    bool replaceable = composition.size() == 1 &&
                       tail.HasTag(kLocalPredictionTag) &&
                       tail.start == tail.end;
    if (!replaceable) {
      return;
    }
  }
  const auto& last_commit = ctx->commit_history().back();
  if (last_commit.type == "punct" || last_commit.type == "raw" ||
      last_commit.type == "thru") {
    // 标点、直接上屏的英文/数字都不构成联想上下文，连续计数清零。
    // 与本地 predictor 的处理保持一致（见 librime-predict/src/predictor.cc）。
    iteration_counter_ = 0;
    return;
  }
  if (last_commit.type == kCandidateType) {
    ++iteration_counter_;
    if (max_iterations_ > 0 && iteration_counter_ >= max_iterations_) {
      // Chain limit reached: stop predicting from predictions.
      iteration_counter_ = 0;
      return;
    }
  } else {
    iteration_counter_ = 0;
  }

  auto candidates = AiPredictStore::Instance().Get(last_commit.text);
  VLOG(1) << "AiPredictor key=[" << last_commit.text << "] cached="
          << candidates.size();
  if (candidates.empty()) {
    return;
  }

  if (!composition.empty()) {
    // 顶掉本地联想 segment，让 AI 候选成为唯一来源。
    composition.pop_back();
  }

  int end = static_cast<int>(ctx->input().length());
  Segment segment(end, end);
  segment.tags.insert(kSegmentTag);
  segment.tags.insert("placeholder");
  ctx->composition().AddSegment(segment);
  ctx->composition().back().tags.erase("raw");

  VLOG(1) << "AiPredictor: added segment end=" << end;
  self_updating_ = true;
  ctx->update_notifier()(ctx);
  self_updating_ = false;
}

AiPredictorComponent::~AiPredictorComponent() {}

AiPredictor* AiPredictorComponent::Create(const Ticket& ticket) {
  return new AiPredictor(ticket);
}

}  // namespace rime
