#ifndef RIME_AI_PREDICT_STORE_H_
#define RIME_AI_PREDICT_STORE_H_

#include <cstdint>
#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace rime {

// Process-wide cache of AI prediction candidates.
//
// Candidates are produced outside Rime (Kotlin side) and pushed in through JNI
// before the predictor/translator run on the input thread, so the only shared
// state is this table: bounded, mutex guarded, copy-in/copy-out.
class AiPredictStore {
 public:
  // New keys beyond this count evict the least recently written key.
  static constexpr size_t kMaxEntries = 32;

  static AiPredictStore& Instance();

  // Replaces the candidate list of |key|. An empty list drops the key.
  void Set(const std::string& key, const std::vector<std::string>& candidates);
  // Returns an empty vector when |key| is unknown.
  std::vector<std::string> Get(const std::string& key) const;
  void Clear(const std::string& key);

 private:
  AiPredictStore() = default;

  void EvictOldestLocked();

  std::map<std::string, std::vector<std::string>> entries_;
  // Write order per key, used to find the oldest entry on eviction.
  std::map<std::string, std::uint64_t> write_order_;
  std::uint64_t write_counter_ = 0;
  mutable std::mutex mutex_;
};

}  // namespace rime

#endif  // RIME_AI_PREDICT_STORE_H_
