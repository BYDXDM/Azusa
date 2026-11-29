#include "ai_predict_store.h"

namespace rime {

AiPredictStore& AiPredictStore::Instance() {
  static AiPredictStore instance;
  return instance;
}

void AiPredictStore::Set(const std::string& key,
                         const std::vector<std::string>& candidates) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (candidates.empty()) {
    entries_.erase(key);
    write_order_.erase(key);
    return;
  }
  if (!entries_.count(key) && entries_.size() >= kMaxEntries) {
    EvictOldestLocked();
  }
  entries_[key] = candidates;
  write_order_[key] = ++write_counter_;
}

std::vector<std::string> AiPredictStore::Get(const std::string& key) const {
  std::lock_guard<std::mutex> lock(mutex_);
  auto found = entries_.find(key);
  if (found == entries_.end()) {
    return {};
  }
  return found->second;
}

void AiPredictStore::Clear(const std::string& key) {
  std::lock_guard<std::mutex> lock(mutex_);
  entries_.erase(key);
  write_order_.erase(key);
}

void AiPredictStore::EvictOldestLocked() {
  if (write_order_.empty()) {
    // Defensive: the two maps are kept in sync, so this cannot happen.
    entries_.clear();
    return;
  }
  auto oldest = write_order_.begin();
  for (auto it = write_order_.begin(); it != write_order_.end(); ++it) {
    if (it->second < oldest->second)
      oldest = it;
  }
  entries_.erase(oldest->first);
  write_order_.erase(oldest);
}

}  // namespace rime
