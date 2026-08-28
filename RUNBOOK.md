# RUNBOOK — lệnh cho máy đo

Tệp này liệt kê CHÍNH XÁC các lệnh cần chạy trên máy đo để tái tạo mọi con số
trong `results/`. Đi theo git (không phải chép tay), vì bản thảo trích số từ
đây phải trỏ đúng lần chạy đang báo cáo (cẩm nang mục "Giá trị mặc định trỏ
tới thư mục lần chạy phải trỏ ĐÚNG lần chạy đang báo cáo").

## Máy đo đã khai báo

_(điền khi chốt cấu hình phần cứng dùng để đo thời gian/bộ nhớ trong bài —
CPU, RAM, hệ điều hành, phiên bản JDK; số liệu thời gian/bộ nhớ PHỤ THUỘC MÁY
theo mục 2.2.5 của cẩm nang, nên phải khai đúng máy này trong mọi bảng có
cột thời gian.)_

## Số lần lặp tối thiểu (mục 2.4.1 cẩm nang)

| Thời gian một lần chạy | Số lần lặp tối thiểu |
|---|---|
| < 1 giây | ≥ 15 |
| 1–10 giây | ≥ 10 |
| 10–120 giây | 5 |
| > 120 giây | 3 (phải nêu lý do trong bài) |

## Làm nóng môi trường

_(điền quy trình warm-up cụ thể trước khi đo — không viết mơ hồ "đã warm-up",
theo mục 2.4.4.)_

## Lệnh chạy

_(điền dần khi có script thật, mỗi lệnh gắn với bảng/hình cụ thể trong bản
thảo, ví dụ:)_

```
# Nội dung 3.1 — Chainstore, 5 lô đều (20% mỗi lô), Tầng 3 (đề xuất)
./run.sh --dataset chainstore --batches 5 --mode incremental --algo irhusp-miner
```

## Cổng chi phí (mục 2.2.8 cẩm nang)

Cổng quyết định một phép kiểm có chạy hay không phải khoá theo THỜI GIAN ĐO
ĐƯỢC hoặc một phép dò chi phí chạy trước, KHÔNG khoá theo số bản ghi. Ghi rõ
cổng đang dùng ở đây khi thiết lập, và đối chiếu ngược sau khi có dữ liệu
thật.
