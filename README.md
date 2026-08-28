# code/ — IRHUSP-Miner & IRHUSP-Rule

Đây là kho mã nguồn (git repo) của đề tài **"Khai thác gia tăng Top-k mẫu chuỗi
và luật hữu ích cao đều đặn cho phân tích khách hàng"**. Toàn bộ thư mục này
là ranh giới công bố: đẩy = `git push`, không có bước lọc thủ công nào trước
khi đẩy (xem CAM_NANG_TONG_HOP.md mục 4.3.0e).

## Hai thuật toán

- **IRHUSP-Miner** (`src/irhusp-miner/`) — khai thác chính xác Top-k mẫu chuỗi
  hữu ích cao đều đặn (regular high-utility sequential pattern), cập nhật gia
  tăng khi cơ sở dữ liệu tăng trưởng, không khai thác lại từ đầu.
- **IRHUSP-Rule** (`src/irhusp-rule/`) — sinh và duy trì luật tuần tự
  (sequential rule) mang trọng số lợi ích từ tập mẫu do IRHUSP-Miner sinh ra,
  kèm 4 độ đo diễn giải: lift, conviction, all-confidence, Kulczynski.

Nền tảng cài đặt: Java trên thư viện SPMF (để tái sử dụng cấu trúc dữ liệu cơ
bản và bảo đảm khả năng đối sánh công bằng với các thuật toán liên quan).

## Cấu trúc thư mục

```
code/
├── src/
│   ├── preprocessing/    Mô-đun 1: đọc giao dịch, dựng q-sequence, chia lô
│   ├── irhusp-miner/     Mô-đun 2: thuật toán IRHUSP-Miner
│   └── irhusp-rule/      Mô-đun 3: thuật toán IRHUSP-Rule
├── tools/                công cụ đọc HIỆN VẬT (không đọc bản thảo) — xem 4.3.0c
├── datasets/             script tải/dựng dữ liệu + manifest checksum, KHÔNG chứa dữ liệu lớn
├── results-probe/        kết quả đo trên máy PHÁT TRIỂN — KHÔNG có cột thời gian/bộ nhớ
├── results/              kết quả đo THỜI GIAN — chỉ từ máy đo đã khai báo trong bài
├── results-invariant/    kết quả dạng bộ đếm — bất biến theo máy, đo ở đâu cũng được
└── RUNBOOK.md            lệnh chạy trên máy đo, đi theo git
```

Ba cây kết quả tách theo THƯ MỤC (không tách bằng cột `is_probe`), theo đúng
quy tắc 4.3.0e của cẩm nang: `results-probe/` không được có cột thời gian và
bộ nhớ; `results/` chỉ ghi từ máy đo đã khai; `results-invariant/` (số lượng
kết quả, số nút duyệt, kích thước cấu trúc dữ liệu…) đo máy nào cũng dùng
được.

## Baseline ba tầng (Mục 8 đề cương)

| Tầng | Vai trò | Thuật toán |
|---|---|---|
| 1 | Khai thác lại từ đầu (cận trên chi phí) | TKUS [12] · regular HUSP [1] · HUSRM [6] |
| 2 | Khai thác gia tăng hiện có (đối thủ trực tiếp) | IncUSP-Miner+ [2] · Pre-HUSPM [16] · US-Rule [7] |
| 3 | Đề xuất | IRHUSP-Miner · IRHUSP-Rule |

Nguyên tắc 2.3.4: mọi cấu hình ở cả ba tầng, kể cả baseline, phải triển khai
trên cùng một bộ cấu trúc dữ liệu, chỉ khác cờ bật/tắt, để tách được đóng góp
THUẬT TOÁN khỏi đóng góp CÀI ĐẶT.

## Trạng thái

Khởi tạo khung thư mục — chưa có dòng code thuật toán nào. Bước tiếp theo
theo Nội dung 1.1 (đề cương Mục 6): định nghĩa hình thức u(t), reg(t) và
chứng minh tính đơn điệu của cận SWU trước khi viết dòng code đầu tiên
(CỔNG 1 của cẩm nang phải qua trước CỔNG 2).
