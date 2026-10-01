# RUNBOOK — lệnh cho máy đo

Tệp này liệt kê CHÍNH XÁC các lệnh cần chạy trên máy đo để tái tạo mọi con số
trong `results/`. Nó tới máy đo **bằng git**, không bằng chép tay: chép tay
không để lại dấu vết nào nói lượt chạy đã dùng bản lệnh nào, nên con số sinh
ra sẽ không tra ngược được về đúng lần chạy đã báo cáo.

## Máy đo đã khai báo

**Dự kiến (chủ nhiệm khai 2026-10-01): Apple M2, 16 GB RAM.** Hệ điều hành, phiên bản
JDK và tên máy điền ở lượt thực nghiệm đầu tiên, từ bản ghi môi trường của chính lượt ấy; máy
chạy lượt đầu là máy đo của dự án và mọi lượt sau dùng đúng máy đó.

Hệ quả phải giữ khi viết lệnh chạy: heap Java đặt vừa 16 GB (khoảng 12 GB), và một lượt hết
bộ nhớ được ghi là không chạy xong (DNF), không bị bỏ khỏi bảng.

Số liệu thời gian và bộ nhớ PHỤ THUỘC MÁY, nên mọi bảng có cột thời gian phải
khai đúng máy này. Ngược lại, các đại lượng dạng BỘ ĐẾM (số kết quả, số nút
duyệt, số lượt quét) không phụ thuộc máy — chúng thuộc `results-invariant/`
và đo ở máy nào cũng dùng được. Hai lớp số ấy phải tách nhau ngay từ lúc ghi,
không phải lúc viết bài.

## Số lần lặp tối thiểu

| Thời gian một lần chạy | Số lần lặp tối thiểu |
|---|---|
| < 1 giây | ≥ 15 |
| 1–10 giây | ≥ 10 |
| 10–120 giây | 5 |
| > 120 giây | 3 (phải nêu lý do trong bài) |

## Làm nóng môi trường

_(điền quy trình warm-up CỤ THỂ trước khi đo: chạy bao nhiêu lượt bỏ đi,
trên dữ liệu nào. Viết "đã warm-up" mà không nói làm gì thì người đọc không
tái lập được, và chính người viết cũng không kiểm lại được.)_

## Lệnh chạy

_(điền dần khi có script thật, mỗi lệnh gắn với bảng/hình cụ thể trong bản
thảo, ví dụ:)_

```
# Chainstore, 5 lô đều (20% mỗi lô), thuật toán đề xuất, chế độ gia tăng
./run.sh --dataset chainstore --batches 5 --mode incremental --algo irhusp-miner
```

## Cổng chi phí

Cổng quyết định một phép kiểm có chạy hay không phải khoá theo THỜI GIAN ĐO
ĐƯỢC hoặc một phép dò chi phí chạy trước, KHÔNG khoá theo số bản ghi. Ghi rõ
cổng đang dùng ở đây khi thiết lập, và đối chiếu ngược sau khi có dữ liệu
thật.
