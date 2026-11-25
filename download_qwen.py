import os
import sys
import time
import urllib.request

url = "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf"
dest = os.path.join("models", "qwen2.5-coder-3b-instruct-q4_k_m.gguf")

if os.path.exists(dest) and os.path.getsize(dest) == 2104932800:
    print(f"File already downloaded and verified: {dest} ({os.path.getsize(dest)} bytes)")
    sys.exit(0)

print(f"Starting download of Qwen2.5-Coder-3B Q4_K_M (2.10 GB)...")
t0 = time.time()
last_report = t0

req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
with urllib.request.urlopen(req) as resp, open(dest, "wb") as f:
    total = int(resp.headers.get("Content-Length", 2104932800))
    downloaded = 0
    chunk_size = 1024 * 1024 * 4  # 4 MB chunks
    while True:
        chunk = resp.read(chunk_size)
        if not chunk:
            break
        f.write(chunk)
        downloaded += len(chunk)
        now = time.time()
        if now - last_report > 5.0 or downloaded == total:
            elapsed = now - t0
            speed_mb = (downloaded / (1024 * 1024)) / max(elapsed, 0.001)
            pct = (downloaded / total) * 100.0
            print(f"[{pct:5.1f}%] {downloaded // (1024 * 1024)}MB / {total // (1024 * 1024)}MB @ {speed_mb:.1f} MB/s")
            last_report = now

print(f"Download complete: {dest} in {time.time() - t0:.1f}s")
