# datasets/ — dữ liệu thực nghiệm và bộ chia lô

Thư mục này chứa **mã dựng dữ liệu** (`build_batches.py`, gói `batching/`) và **manifest**
(`manifests/`), không chứa dữ liệu. Dữ liệu sinh ra nằm ngoài kho (vài GB) dưới một thư mục do
người chạy chọn bằng `--out`; manifest ghi mọi tệp **tương đối** với thư mục ấy, kèm mã băm
SHA-256 và cỡ, nên ai có cùng tệp nguồn cũng dựng lại và đối chiếu được từng byte.

Mã chỉ dùng thư viện chuẩn của Python, để chạy được trên máy đo không cài thêm gì.

## Mô hình tăng trưởng

Cơ sở dữ liệu chỉ lớn lên bằng cách **thêm chuỗi mới vào cuối**; không chuỗi nào đã có bị nối dài
(Ishita, Ahmed, Leung 2022, Định nghĩa 15; quy ước của nhóm trong `pre-huspm-adaptive`). Mọi bộ dùng
**nguyên tệp phát hành của nhóm** (GitHub `tran-minh-thai/huspm-datasets`), theo **thứ tự dòng**: phần
gốc là các chuỗi đầu tệp, phần còn lại chia thành K khối chuỗi liên tiếp cỡ lệch nhau tối đa một chuỗi
(giao thức **new**; K = 100 theo Pre-HUSPM, 10/20/50 cho phép so cỡ lô). Bộ chạy
(`experiments.BatchSource`) từ chối mọi lô chứa giao dịch của một khách đã có ở phần trước.

## Bộ dữ liệu

| Bộ | Nguồn | Phần gốc | Phần tăng | Vai trò |
|---|---|---|---|---|
| SIGN, LEVIATHAN, FIFA, BIBLE, BMS1 | `huspm-datasets`, bản phát hành `v1.2.1-measured-quantity` | 230, 2834, 10450, 21369, 39601 chuỗi đầu tệp (cột OD.Num, Bảng 16 của Pre-HUSPM) | phần còn lại | so trực tiếp với Pre-HUSPM |
| KOSARAK10K | như trên: 10.000 dòng chuỗi đầu của `KOSARAK_seq.txt` | 1000 | 9000 | cùng cỡ Kosarak10k của Pre-HUSPM (10.000 chuỗi, OD.Num 1000) |
| C8T1S5I8N5K | như trên; 47.132 chuỗi (dòng cuối tệp là `-2`, chuỗi rỗng, bị bỏ) | 27.133 | 19.999 | sự kiện nhiều mặt hàng; như dự án 03 |
| ONLINE_RETAIL_II_ALL | như trên | 383 | 4000 (100 lô × 40) | dữ liệu bán lẻ thật: một khách là một chuỗi, một hoá đơn là một itemset (22,78 mặt hàng); số lượng và lợi nhuận do bản phát hành sinh |
| TAFENG | `huspm-datasets`, bản phát hành `hausp-ub-v2-tafeng` (tệp của dự án 02) | 22.266 | 10.000 (100 lô × 100) | dữ liệu thật, utility đo được: một khách là một chuỗi, một ngày mua là một itemset |
| TAFENG_C20 … C80 | n = ⌊32.266·P/100⌋ khách đầu theo **mã băm SHA-256 của mã khách** (`TAFENG/customer-order.csv`, như M06), giữ thứ tự dòng của tệp Ta-Feng | n − 100·P | 100·P (100 lô × P) | thực nghiệm theo cỡ; tập 100% là TAFENG |

Tệp nguồn được chọn theo **mã băm trong manifest của bản phát hành**, không theo tên tệp; số chuỗi lệch
bảng trên thì công cụ dừng. Mặt hàng ghi nhiều lần trong một itemset (12.676 lần ở ONLINE_RETAIL_II_ALL)
được gộp bằng cộng số lượng, nên utility của itemset không đổi; số lần gộp ghi trong manifest
(`filters_and_drops`).

## Cách dựng đã thôi dùng

Giữ trong mã và manifest để tra ngược, **không** chạy được trong thực nghiệm (bộ chạy từ chối):

- giao thức **ext** và **mix** cho dữ liệu SPMF (nối đuôi chuỗi gốc vào các lô);
- `retail` (Online Retail II dựng từ UCI, The Complete Journey) và `tafeng` (Ta-Feng chia theo ngày),
  chia theo tuần hoặc ngày: lô nối thêm giao dịch vào chuỗi của khách cũ.

## Chạy

```bash
python3 datasets/build_batches.py spmf --dataset SIGN --source-dir DIR \
    --release-manifest DIR/MANIFEST.sha256 --release v1.2.1-measured-quantity \
    --out ~/data-local/regular-topk-husp-incremental/splits --k 10 20 50 100
python3 datasets/build_batches.py spmf --dataset TAFENG --source-dir DIR_TAFENG \
    --release-manifest DIR_TAFENG/MANIFEST.sha256 --release hausp-ub-v2-tafeng \
    --out ~/data-local/regular-topk-husp-incremental/splits --k 100
python3 datasets/build_batches.py tafeng-subsets --release-dir DIR_TAFENG \
    --release-manifest DIR_TAFENG/MANIFEST.sha256 --release hausp-ub-v2-tafeng \
    --source ta_feng_all_months_merged.csv --out ~/data-local/regular-topk-husp-incremental/splits
python3 datasets/check_subsets.py --out ~/data-local/regular-topk-husp-incremental/splits
java -cp target/classes preprocessing.SplitCheck OUT/SIGN/full.csv OUT/SIGN/new-K100
```

Mỗi lần chia, công cụ tự kiểm rằng ghép phần gốc và các lô theo thứ tự cho lại đúng cơ sở dữ liệu
đầy đủ, và không ghi gì nếu kiểm hỏng. `SplitCheck` lặp lại phép kiểm ấy bằng chính mã Java đọc
dữ liệu (`SequenceBuilder.build` rồi `merge` từng lô). Phép kiểm đơn vị:
`cd datasets && python3 -m unittest batching.test_batching`.

## Số cho bài báo

`datasets/export_numbers.py` đọc manifest các cách chia `new-K100` rồi ghi **mọi số mà mục dữ liệu của bài trích** vào
`datasets/data-numbers.json`: số chuỗi, số mặt hàng phân biệt, số itemset, số lần mặt hàng xuất hiện, tổng utility, phần
đầu, số chuỗi mỗi lô, số lần gộp mặt hàng lặp; với tập con Ta-Feng thêm tỉ lệ so với bộ đầy đủ và **ngày giao dịch đầu,
cuối** của phần đầu và của lô cuối, cùng **tứ phân vị ngày mua đầu tiên** của khách phần đầu và khách phần tăng (theo
hạng gần nhất: giá trị ở hạng ⌈p·N⌉), cho quy tắc mã băm, quy tắc dòng đầu (để so) và bộ đầy đủ. Số nguyên và tỉ lệ dạng tử/mẫu, không làm
tròn, kèm mã băm của mọi tệp đầu vào. Công cụ từ chối cách chia có lô nối dài chuỗi. `--check` thoát khác 0 khi tệp đã
cũ. Phía bài đọc tệp này bằng công cụ của mình (`paper/tools/`) để sinh macro và bảng; bài không gõ tay số nào.

Định dạng mỗi tệp phần: `customer_id,timestamp,item_id,quantity,unit_profit`, xuống dòng LF.

## Bộ không dùng, kèm lý do

| Bộ | Lý do |
|---|---|
| Chainstore, Foodmart (SPMF) | không có mã khách hàng (theo phiếu M02) |
| KOSARAK đầy đủ (990.002 chuỗi) | quá lớn; chủ nhiệm chốt dùng 10.000 chuỗi đầu (KOSARAK10K), cùng cỡ thực nghiệm của Pre-HUSPM |
| Olist Brazilian E-Commerce | tỉ lệ khách mua lại khoảng 3%, không đủ lần lặp để đo độ đều đặn |
| Instacart | không có giá, không tính được utility nếu không ghép bảng giá ngoài |
| The Complete Journey (đã dựng, `week-W11`, 91 lô) | **loại khỏi thực nghiệm (quyết định sau M05).** Không ngưỡng đều đặn nào cho Top-10 đầy ở mọi vòng trong giới hạn chạy: ρ = 20 để Top-10 không đầy ở 27/92 vòng; ρ = 30 thì cập nhật gia tăng vượt 1800 s ở vòng 77 và khai thác lại mất 509 s ở vòng 68, quá 600 s ở vòng 91 (máy phát triển; `results-invariant/m05-rho-calibration-calendar-splits/`). Cách chia theo tuần cũng nối dài chuỗi khách cũ. Manifest và cách dựng giữ nguyên |
| Online Retail II dựng riêng từ UCI (`ONLINE_RETAIL_II`, `week-W5`) | thay bằng bản của nhóm `ONLINE_RETAIL_II_ALL` (2026-10-01); bản tự dựng còn chia theo tuần, nối dài chuỗi khách cũ |
| Online Retail II dựng theo dòng hoá đơn hay theo khách × tháng (dự án 03) | dự án 03 đo: với ngưỡng cố định không có ngưỡng nào vừa chạy xong vừa cho mẫu; ở đây dựng lại theo hoá đơn và cả lịch sử khách hàng, rủi ro mật độ vẫn còn và phải đo lại bằng Top-k |
