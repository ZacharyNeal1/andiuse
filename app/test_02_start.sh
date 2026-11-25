#!/bin/sh
am start -S -n com.nealware.andiuse/.AdbMainActivity --es prompt "Text Dad 'Made it home safe', put on my sleep playlist on Spotify, and set an alarm for 7:30 AM"
sleep 1
settings put secure enabled_accessibility_services com.nealware.andiuse/com.nealware.andiuse.AndiuseAccessibilityService
settings put secure accessibility_enabled 1
