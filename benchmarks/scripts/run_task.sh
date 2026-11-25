#!/system/bin/sh
PROMPT=$(cat /data/local/tmp/prompt.txt)
am start -n com.nealware.andiuse/.AdbMainActivity --es prompt "$PROMPT"
