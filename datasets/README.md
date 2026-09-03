# datasets/ — dữ liệu thực nghiệm

Chỉ chứa SCRIPT tải/dựng dữ liệu và MANIFEST checksum, KHÔNG chứa dữ liệu
lớn. Dữ liệu lớn để ở kho riêng hoặc ở một bản phát hành; kho này ghim phiên
bản của nó bằng manifest checksum được commit ngay tại đây, để một bản sao
của kho dựng lại được đúng bộ dữ liệu đã dùng.

## Bốn tiêu chí lựa chọn

1. Có mã khách hàng để dựng chuỗi theo từng khách hàng.
2. Có thời gian giao dịch đủ dài, đủ lần lặp để tính độ đều đặn và chia lô
   mô phỏng cơ sở dữ liệu tăng trưởng.
3. Có số lượng và đơn giá/lợi nhuận THẬT để tính độ hữu ích — không phải
   giá trị gán tổng hợp.
4. Đủ lớn, công khai, được cộng đồng nghiên cứu dùng để thuận tiện so sánh.

## Dữ liệu dùng chính thức

| Bộ dữ liệu | Vai trò | Chia lô |
|---|---|---|
| Chainstore (SPMF) | so sánh hiệu năng, dùng chuẩn bởi các công trình gần hướng | 5 lô đều (20%/lô); bổ sung 10/20/30/40% để dò độ nhạy cỡ lô |
| Foodmart (SPMF) | bổ trợ cho phép so hiệu năng | như Chainstore |
| Dunnhumby, The Complete Journey | minh chứng ứng dụng thực tế (~2500 hộ gia đình, >275k giỏ hàng) | khởi tạo = các tuần đầu, mỗi lô tiếp = 1 tháng |
| UCI Online Retail II | dữ liệu dự phòng cho Dunnhumby nếu cần kiểm tra độc lập | — |

⚠️ Dunnhumby: tải qua mirror Kaggle, bản gốc kèm hướng dẫn trên Mendeley
Data, hoặc nguồn chính thức dunnhumby.com (yêu cầu đăng ký tài khoản). Ghi
rõ NGUỒN TẢI THẬT và ngày tải vào `manifest.md` khi tải — bản mirror có thể
khác bản gốc.

## Dữ liệu KHÔNG dùng làm chính, kèm lý do đo được

| Bộ dữ liệu | Lý do loại |
|---|---|
| Kosarak, Retail (SPMF) | Độ hữu ích do người dùng tự gán tổng hợp, không phải giá trị thật — chỉ dùng thêm nếu cần kiểm khả năng mở rộng trên dữ liệu lớn/thưa |
| Olist Brazilian E-Commerce | Tỉ lệ khách hàng mua lại rất thấp (~3%) — không đủ lần lặp để tính độ đều đặn có ý nghĩa |
| Instacart Market Basket Analysis | Không kèm giá/chi phí sản phẩm khi công bố — không tính trực tiếp được độ hữu ích trừ khi ghép thêm bảng giá ngoài, phát sinh bước xử lý ngoài phạm vi đề tài |

## manifest.md

_(tạo khi tải dữ liệu thật: mỗi dòng ghi tên file, nguồn tải, ngày tải,
checksum SHA-256, và commit hash của script đã sinh ra nó — đó là bộ tối
thiểu để một người khác dựng lại đúng bộ dữ liệu này. Bộ sinh ngẫu nhiên
trong tiền xử lý, nếu có, PHẢI seed theo TỪNG file đầu vào chứ không seed
dùng chung cho cả mẻ: seed chung làm kết quả của một file phụ thuộc vào thứ
tự xử lý các file khác, nên chạy lại một file lẻ sẽ ra khác.)_
