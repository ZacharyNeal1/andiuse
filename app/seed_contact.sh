raw=$(content insert --uri content://com.android.contacts/raw_contacts --bind account_type:s: --bind account_name:s:)
id=$(echo "$raw" | grep -o '[0-9]\+')
content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:Dad
content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:5551234567 --bind data2:i:2
content query --uri content://contacts/phones
