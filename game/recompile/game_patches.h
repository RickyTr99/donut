// What patches.txt needs around the generated code. The guards come from The Simpsons Game Recompiled by YesterMester.
#pragma once

#include <sys/types.h>
#include <unistd.h>

#include <cstdio>
#include <unordered_map>

#include "native_gpu_command_storage.h"
#include "native_gpu_direct_draws.h"
#include "native_gpu_recorded.h"
#include "native_gpu_recorded_view.h"

namespace simpsons::native_gpu_calls {
bool TryUnlockCoherency(PPCContext&, uint8_t*);
bool TryRetirementChunk(PPCContext&, uint8_t*);
bool TryClearResolveDraw(PPCContext&, uint8_t*);
bool TryCopyResolveDraw(PPCContext&, uint8_t*);
bool TryIndirectConstants(PPCContext&, uint8_t*);
bool TryShaderSetup(uint32_t, PPCContext&, uint8_t*);
bool TryPrimaryShaderReference(PPCContext&, uint8_t*);
bool TryShaderState(uint32_t, PPCContext&, uint8_t*);
}  // namespace simpsons::native_gpu_calls

// mfmsr only has to say whether this thread holds the global lock: count its depth instead of taking the mutex.
inline i32& ppc_global_lock_depth_() {
  static thread_local i32 depth = 0;
  return depth;
}
#undef REX_CHECK_GLOBAL_LOCK
#undef REX_ENTER_GLOBAL_LOCK
#undef REX_LEAVE_GLOBAL_LOCK
#define REX_CHECK_GLOBAL_LOCK() (ppc_global_lock_depth_() ? u64(0) : u64(0x8000))
#define REX_ENTER_GLOBAL_LOCK()                          \
  do {                                                   \
    rex::thread::global_critical_region::mutex().lock(); \
    ppc_global_lock_count_().fetch_add(1);               \
    ++ppc_global_lock_depth_();                          \
  } while (0)
#define REX_LEAVE_GLOBAL_LOCK()                            \
  do {                                                     \
    --ppc_global_lock_depth_();                            \
    ppc_global_lock_count_().fetch_sub(1);                 \
    rex::thread::global_critical_region::mutex().unlock(); \
  } while (0)

// The runtime recovers pages the game may write; nothing to do before a store.
#define HandPatchEnsureWritable(address, bytes) ((void)0)
#define HandPatchEnsureWritable16 HandPatchEnsureWritable
#define HandPatchEnsureWritable49 HandPatchEnsureWritable
#define HandPatchEnsureWritable65 HandPatchEnsureWritable
#define HandPatchWaitForField49 HandPatchWaitForField
#define HandPatchWaitForField50 HandPatchWaitForField

inline thread_local int g_HandPatchSub82A41E40Depth = 0;

// Waits briefly for another thread to fill a pointer.
inline uint32_t HandPatchWaitForField(uint8_t* base, uint32_t field, int max_ms) {
  for (int i = 0; i < max_ms; ++i) {
    uint32_t v = __builtin_bswap32(*(volatile uint32_t*)(base + field));
    if (v >= 0x10000u) return v;
    usleep(1000);
  }
  return 0;
}

// Zeroed guest memory for objects the game uses before building them, one slot per owner.
inline uint32_t HandPatchSlot(std::unordered_map<uint32_t, uint32_t>& owners, uint32_t& next, uint32_t size,
                              uint32_t owner, bool& fresh) {
  auto [it, added] = owners.try_emplace(owner, next);
  if (added) next += size;
  fresh = added;
  return it->second;
}

inline uint32_t HandPatchGetScratchCursor49(uint32_t owner, uint8_t*) {
  static std::unordered_map<uint32_t, uint32_t> owners;
  static uint32_t next = 0xC8000000u;
  bool fresh;
  return HandPatchSlot(owners, next, 0x400000u, owner, fresh);
}

inline uint32_t HandPatchGetHashtableContainer50(uint32_t owner, uint8_t* base) {
  static std::unordered_map<uint32_t, uint32_t> owners;
  static uint32_t next = 0xD0000000u;
  bool fresh;
  uint32_t at = HandPatchSlot(owners, next, 0x1000u, owner, fresh);
  if (fresh) {
    auto* words = reinterpret_cast<uint32_t*>(base + at);
    words[0] = __builtin_bswap32(at + 64);  // buckets
    words[1] = 0;                           // count
    words[2] = __builtin_bswap32(64u);      // capacity
    words[9] = 0;                           // bytes in use
  }
  return at;
}

inline uint32_t HandPatchGetResourceContainer50(uint32_t owner, uint8_t* base) {
  static std::unordered_map<uint32_t, uint32_t> owners;
  static uint32_t next = 0xC0000000u;
  bool fresh;
  uint32_t at = HandPatchSlot(owners, next, 0x1000u, owner, fresh);
  if (fresh) reinterpret_cast<uint32_t*>(base + at)[2] = __builtin_bswap32(1u);
  return at;
}
