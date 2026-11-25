with open(r'C:\Users\zachn\Desktop\Local Codex\andiuse\backend\src\policy.ts', 'r', encoding='utf-8') as f:
    c = f.read()
c = c.replace(
    'if (error instanceof HttpError || init.signal?.aborted) throw error;',
    'console.error("VENDOR_EX:", error); if (error instanceof HttpError || init.signal?.aborted) throw error;'
)
with open(r'C:\Users\zachn\Desktop\Local Codex\andiuse\backend\src\policy.ts', 'w', encoding='utf-8', newline='\n') as f:
    f.write(c)
