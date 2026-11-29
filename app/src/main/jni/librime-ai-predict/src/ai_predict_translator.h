#ifndef RIME_AI_PREDICT_TRANSLATOR_H_
#define RIME_AI_PREDICT_TRANSLATOR_H_

#include <rime/translator.h>

namespace rime {

class Context;

// Fills the placeholder segment created by AiPredictor with the candidates
// cached in AiPredictStore for the last committed text.
class AiPredictTranslator : public Translator {
 public:
  explicit AiPredictTranslator(const Ticket& ticket);

  an<Translation> Query(const string& input, const Segment& segment) override;

 private:
  int max_candidates_ = 3;
};

class AiPredictTranslatorComponent : public AiPredictTranslator::Component {
 public:
  AiPredictTranslatorComponent() = default;
  virtual ~AiPredictTranslatorComponent();

  AiPredictTranslator* Create(const Ticket& ticket) override;
};

}  // namespace rime

#endif  // RIME_AI_PREDICT_TRANSLATOR_H_
