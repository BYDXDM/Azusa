#ifndef RIME_AI_PREDICTOR_H_
#define RIME_AI_PREDICTOR_H_

#include <rime/processor.h>

namespace rime {

class Context;

// Hooks the engine's context updates: when the composition is empty (nothing
// being typed) and there is committed history, it looks the last committed
// text up in AiPredictStore and, on a hit, appends an empty placeholder
// segment tagged "ai_prediction" that AiPredictTranslator fills with the
// cached candidates.
class AiPredictor : public Processor {
 public:
  explicit AiPredictor(const Ticket& ticket);
  virtual ~AiPredictor();

  ProcessResult ProcessKeyEvent(const KeyEvent& key_event) override;

 protected:
  void OnContextUpdate(Context* ctx);
  void OnSelect(Context* ctx);

 private:
  enum Action { kUnspecified, kSelect, kDelete };
  Action last_action_ = kUnspecified;
  // Guards the recursive update issued from OnContextUpdate itself.
  bool self_updating_ = false;
  int iteration_counter_ = 0;  // times has been predicted in a row
  int max_iterations_ = 1;

  connection select_connection_;
  connection context_update_connection_;
};

class AiPredictorComponent : public AiPredictor::Component {
 public:
  AiPredictorComponent() = default;
  virtual ~AiPredictorComponent();

  AiPredictor* Create(const Ticket& ticket) override;
};

}  // namespace rime

#endif  // RIME_AI_PREDICTOR_H_
