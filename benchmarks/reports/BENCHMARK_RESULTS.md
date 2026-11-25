# Production Benchmark Results

**Target Device:** `52121FDAP00102`  
**Date:** 2026-10-26 00:43:11  

| Task Name | Total Elapsed Time (ms) | Reflex Hits (Count) | LLM Turns & Models Used | Task Accuracy / Outcome Status |
| :--- | :--- | :--- | :--- | :--- |
| **Benchmark 1: Walled-Garden Social Messaging** | 30158 ms ⏱️ | **1** hits ⚡ | 9 turns (6x FAST_LITE, 3x SMART_FLASH) | ✅ PASS |
| **Benchmark 2: OS System Logic & Multi-Item Evaluation** | 31600 ms ⏱️ | **1** hits ⚡ | 11 turns (9x FAST_LITE, 2x SMART_FLASH) | ✅ PASS |
| **Benchmark 3: Web-App / Educational Information Extraction** | 60815 ms ⏱️ | **1** hits ⚡ | 16 turns (10x FAST_LITE, 6x SMART_FLASH) | ✅ PASS |

## Detailed Task Breakdown

### Benchmark 1: Walled-Garden Social Messaging
- **Prompt:** `"text josh on instagram, text him 'meow'"`
- **Final Status:** `COMPLETE`
- **Result Message:** The message 'meow' is visibly present in the chat with Joshua Dwight.
- **Total Duration:** 30158 ms (Target: <=4500 ms)
- **Reflex Hits:** 1
- **LLM Turns:** 9 (Models: {'FAST_LITE': 6, 'SMART_FLASH': 3})
- **Timings Summary:** {"totalDurationMs": 30158, "totalPerceptionMs": 1098, "totalLlmMs": 18824, "totalActionMs": 9201, "totalStabilizeMs": 1, "perceptionPct": "3.6%", "llmPct": "62.4%", "actionPct": "30.5%", "stabilizePct": "0.0%"}
- **Trace File:** [`benchmark_task_1_efca8ca1-30eb-45eb-bf79-ee8ea9e7a868.json`](benchmark_task_1_efca8ca1-30eb-45eb-bf79-ee8ea9e7a868.json)

### Benchmark 2: OS System Logic & Multi-Item Evaluation
- **Prompt:** `"delete 2 of my earliest inactive alarms"`
- **Final Status:** `COMPLETE`
- **Result Message:** Two earliest inactive alarms have been deleted.
- **Total Duration:** 31600 ms (Target: <=5000 ms)
- **Reflex Hits:** 1
- **LLM Turns:** 11 (Models: {'FAST_LITE': 9, 'SMART_FLASH': 2})
- **Timings Summary:** {"totalDurationMs": 31600, "totalPerceptionMs": 447, "totalLlmMs": 25389, "totalActionMs": 5604, "totalStabilizeMs": 2, "perceptionPct": "1.4%", "llmPct": "80.3%", "actionPct": "17.7%", "stabilizePct": "0.0%"}
- **Trace File:** [`benchmark_task_2_2cf0acd1-18d6-4560-8179-e7d4e8f64187.json`](benchmark_task_2_2cf0acd1-18d6-4560-8179-e7d4e8f64187.json)

### Benchmark 3: Web-App / Educational Information Extraction
- **Prompt:** `"go to notebook lm and see what i need to do for each of my classes this upcoming week"`
- **Final Status:** `COMPLETE`
- **Result Message:** No class materials or upcoming tasks are available in NotebookLM yet.
- **Total Duration:** 60815 ms (Target: <=6500 ms)
- **Reflex Hits:** 1
- **LLM Turns:** 16 (Models: {'FAST_LITE': 10, 'SMART_FLASH': 6})
- **Timings Summary:** {"totalDurationMs": 60815, "totalPerceptionMs": 1254, "totalLlmMs": 40632, "totalActionMs": 18758, "totalStabilizeMs": 0, "perceptionPct": "2.1%", "llmPct": "66.8%", "actionPct": "30.8%", "stabilizePct": "0.0%"}
- **Trace File:** [`benchmark_task_3_a762c56c-58e0-45e8-b4bb-7f7d6ab32a5b.json`](benchmark_task_3_a762c56c-58e0-45e8-b4bb-7f7d6ab32a5b.json)

