import subprocess
import time

from pathlib import Path
_tmp_dir = Path(__file__).resolve().parents[1] / "tmp"
_tmp_dir.mkdir(parents=True, exist_ok=True)

def adb(cmd):
    return subprocess.run(f"adb -s emulator-5554 {cmd}", shell=True, capture_output=True, text=True).stdout.strip()

print("Setting up Dad contact...")
# Insert raw contact
res = adb("shell content insert --uri content://com.android.contacts/raw_contacts --bind account_name:n: --bind account_type:n:")
print("raw_contacts insert:", res)

# Find the raw_contact_id
raw_id = "1"
query = adb("shell content query --uri content://com.android.contacts/raw_contacts --projection _id")
print("raw query:", query)
for line in query.splitlines():
    if "_id=" in line:
        raw_id = line.split("_id=")[1].split(",")[0].strip()

# Insert name "Dad"
res_name = adb(f"shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{raw_id} --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:Dad")
print("name insert:", res_name)

# Insert phone
res_phone = adb(f"shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{raw_id} --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:5551234567 --bind data2:i:2")
print("phone insert:", res_phone)

# Verify contacts
phones = adb("shell content query --uri content://contacts/phones --projection display_name:number")
print("Verified contacts:\n", phones)

# Now generate 2 sample photos in DCIM/Camera/
print("\nCreating 2 sample photos in DCIM/Camera/...")
adb("shell mkdir -p /sdcard/DCIM/Camera")
from PIL import Image, ImageDraw

img1 = Image.new('RGB', (800, 600), color=(73, 109, 137))
d1 = ImageDraw.Draw(img1)
d1.text((350, 280), "Photo 1", fill=(255, 255, 0))
img1.save(_tmp_dir / "photo1.jpg")

img2 = Image.new('RGB', (800, 600), color=(140, 70, 110))
d2 = ImageDraw.Draw(img2)
d2.text((350, 280), "Photo 2", fill=(255, 255, 255))
img2.save(_tmp_dir / "photo2.jpg")

subprocess.run(f"adb -s emulator-5554 push {_tmp_dir / 'photo1.jpg'} /sdcard/DCIM/Camera/photo1.jpg", shell=True)
subprocess.run(f"adb -s emulator-5554 push {_tmp_dir / 'photo2.jpg'} /sdcard/DCIM/Camera/photo2.jpg", shell=True)

# Scan media files into media store
adb("shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/DCIM/Camera/photo1.jpg")
adb("shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/DCIM/Camera/photo2.jpg")

print("Media scan completed.")
