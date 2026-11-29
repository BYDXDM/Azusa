#include <rime/component.h>
#include <rime/registry.h>
#include <rime_api.h>

#include "ai_predictor.h"
#include "ai_predict_translator.h"

using namespace rime;

static void rime_ai_predict_initialize() {
  Registry& r = Registry::instance();
  r.Register("ai_predictor", new AiPredictorComponent());
  r.Register("ai_predict_translator", new AiPredictTranslatorComponent());
}

static void rime_ai_predict_finalize() {}

RIME_REGISTER_MODULE(ai_predict)
