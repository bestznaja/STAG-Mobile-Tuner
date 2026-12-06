# STAG-200 Mobile Tuner (AC200)

แอป Android สำหรับเชื่อมต่อกล่องควบคุมแก๊ส **AC STAG-200** ผ่านสายจูน USB OTG (Prolific / FTDI / CH340) และอ่านค่า OBD2 (Bluetooth / Wi-Fi)

## ฟีเจอร์หลัก
- **Dashboard:** แสดงค่า Real-time (เวลาฉีด Petrol/Gas 4 สูบ, MAP, แรงดันแก๊ส, อุณหภูมิหม้อต้ม, แบตเตอรี่, RPM, OBD2 STFT/LTFT) + Data Recorder (.csv)
- **Map & Grid:** อ่าน/เขียนกราฟ Multiplier (`F0 0C` / `F0 0B`), ดึงเส้นฟ้า/เขียว (`F0 5A`), ปรับค่าตัวเลขทีละ 0.01
- **Torque Log Analyzer:** วิเคราะห์ไฟล์ `trackLog.csv` และปรับกราฟตามคำแนะนำอัตโนมัติ
- **Gauge & .UST:** แสดงโวลต์เกจแก๊สสด, ตั้งค่า LED Thresholds 4 ดวง, เปิด/บันทึกไฟล์ `.ust`
- **Diagnostics:** อ่านโค้ดข้อผิดพลาด (`F0 82`) และแปลเป็นภาษาไทยครบทั้ง 19 โค้ด
