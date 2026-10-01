# datasets/ — dữ liệu thực nghiệm và bộ chia lô

Thư mục này chứa **mã dựng dữ liệu** (`build_batches.py`, gói `batching/`) và **manifest**
(`manifests/`), không chứa dữ liệu. Dữ liệu sinh ra nằm ngoài kho (vài GB) dưới một thư mục do
người chạy chọn bằng `--out`; manifest ghi mọi tệp **tương đối** với thư mục ấy, kèm mã băm
SHA-256 và cỡ, nên ai có cùng tệp nguồn cũng dựng lại và đối chiếu được từng byte.

Mã chỉ dùng thư viện chuẩn của Python, để chạy được trên máy đo không cài thêm gì.

## Bộ dữ liệu

| Bộ | Nguồn | Phần gốc | Phần tăng | Vai trò |
|---|---|---|---|---|
| SIGN, LEVIATHAN, FIFA, BIBLE, BMS1 | `huspm-datasets`, bản phát hành `v1.2.1-measured-quantity` | 230, 2834, 10450, 21369, 39601 chuỗi đầu tệp (cột OD.Num, Bảng 16 của Pre-HUSPM) | phần còn lại | so trực tiếp với Pre-HUSPM |
| KOSARAK10K | như trên: 10.000 dòng chuỗi đầu của `KOSARAK_seq.txt` | 1000 | 9000 | cùng cỡ Kosarak10k của Pre-HUSPM (10.000 chuỗi, OD.Num 1000) |
| C8T1S5I8N5K | như trên; 47.132 chuỗi (dòng cuối tệp là `-2`, chuỗi rỗng, bị bỏ) | 27.133 | 19.999 | sự kiện nhiều mặt hàng; như dự án 03 |
| Online Retail II | UCI, `online_retail_II.xlsx` | tuần 0..5 (`--w0 5`) | mỗi tuần một lô, 100 lô | dữ liệu thật |
| The Complete Journey | dunnhumby, `transaction_data.csv` | tuần 1..11, tức 11 tuần (`--w0 11`; `WEEK_NO` bắt đầu từ 1) | mỗi tuần một lô, 91 lô | dữ liệu thật |
| Ta-Feng | bản phát hành nhóm `hausp-ub-v2-tafeng` (tệp của dự án 02), nguyên tệp; ngày lấy từ `ta_feng_all_months_merged.csv` | ngày 0..19 (`--w0 19`) | mỗi ngày một lô, 100 lô | dữ liệu thật, utility đo được |

Tệp nguồn SPMF được chọn theo **mã băm trong manifest của bản phát hành**, không theo tên tệp;
số chuỗi lệch bảng trên thì công cụ dừng.

## Ba giao thức tăng cho dữ liệu SPMF (không có mốc thời gian)

Mỗi giao thức nhận K lô (100 theo Pre-HUSPM; 10, 20, 50 cho phép so cỡ lô, cùng phần gốc và cùng
tổng phần tăng).

- **new** — phần gốc là các chuỗi đầu tệp; phần còn lại chia thành K khối chuỗi liên tiếp, cỡ
  lệch nhau tối đa một chuỗi.
- **ext** — mọi chuỗi có mặt từ phần gốc với phần đầu ⌈L/2⌉ sự kiện (ít nhất 1); sự kiện thứ j
  (từ 0) của phần đuôi dài m vào lô ⌊j·K/m⌋ + 1. Số chuỗi không đổi, nên ngưỡng Top-k không thể
  giảm: đây là kịch bản đối chứng.
- **mix** — phần gốc là phần đầu của các chuỗi gốc; lô t gồm lát đuôi thứ t của chúng và khối
  chuỗi mới thứ t, nguyên vẹn.

## Dữ liệu thật: chuỗi là cả lịch sử của một khách hàng, chia theo tuần

- **Online Retail II.** Bỏ hoá đơn huỷ (mã bắt đầu bằng `C`), dòng không có mã khách hàng, số lượng
  hoặc đơn giá ≤ 0, dòng không có ngày, và mã không phải sản phẩm (`POST`, `DOT`, `BANK CHARGES`…),
  như dự án 03. Hai trang tính chồng lấn ở cuối năm 2010: hoá đơn lấy từ trang đầu tiên chứa nó,
  và manifest đếm số hoá đơn chồng lấn cùng số hoá đơn có dòng khác nhau giữa hai trang.
  Sự kiện là một hoá đơn; tuần đếm từ thứ Hai của ngày đầu tiên.
- **The Complete Journey.** Bỏ dòng có số lượng hoặc giá trị bán ≤ 0. Sự kiện là một giỏ hàng;
  tuần là cột `WEEK_NO`.
- Cả hai: mặt hàng lặp trong một sự kiện được cộng số lượng; lợi nhuận đơn vị của một mặt hàng là
  **đơn giá trung vị, đổi sang số nguyên đơn vị tiền** (làm tròn nửa lên): xu cho Online Retail II,
  **một phần trăm xu** cho The Complete Journey — ở đó có sản phẩm bán theo số lượng hàng chục nghìn
  với đơn giá trung vị chỉ khoảng 0,0021, và tính theo xu thì 27 sản phẩm thành 0 và mất khoảng 7,5%
  giá trị bán. Manifest ghi đơn vị (`unit_profit_unit`); mặt hàng nào vẫn làm tròn thành 0 thì bị bỏ
  và được đếm. Mã mặt hàng được đánh số 1.. theo thứ tự mã gốc.
  Thứ tự chuỗi là thứ tự khách hàng mua lần đầu; mốc thời gian của sự kiện là hạng của nó theo
  thời gian, nên hai hoá đơn cùng phút của một khách vẫn là hai sự kiện.
- Lô t gồm mọi sự kiện của tuần W0 + t; tuần không có giao dịch vẫn là một lô, rỗng. Phần gốc gồm các tuần từ tuần
  đầu tiên có giao dịch tới W0: Online Retail II đánh số từ 0, The Complete Journey từ 1.

## Ta-Feng: dùng nguyên tệp của bản phát hành, chỉ lấy thêm ngày

Chuỗi, mặt hàng, số lượng và lợi nhuận đơn vị đọc **nguyên** từ `tafeng/TAFENG_seq.txt` và
`tafeng/TAFENG_eui.txt` của bản phát hành `hausp-ub-v2-tafeng` (chọn theo mã băm trong manifest
của bản phát hành), tức đúng bộ Ta-Feng dự án 02 đã dùng: mỗi chuỗi là cả lịch sử một khách, mỗi
sự kiện là một khách trong một ngày, lợi nhuận đơn vị là trung vị SALES_PRICE/AMOUNT (NT$, số
nguyên, ít nhất 1). Tệp phát hành không có ngày, nên tệp gốc chỉ dùng để **lấy ngày** của từng
sự kiện, và chỉ sau khi áp đúng quy tắc dựng của bản phát hành lên tệp gốc cho lại **từng byte**
cả hai tệp phát hành; lệch một byte thì công cụ dừng.

Mã chuỗi là `S<số dòng trong tệp phát hành>`, để tra ngược được. Thứ tự chuỗi là thứ tự mua lần
đầu (ngày, rồi số dòng). Ngày 0 là 2000-11-01; lô t gồm mọi sự kiện của ngày 19 + t.

**Tập con theo cỡ** (`--percent 20 40 60 80 100`, manifest `TAFENG/day-D19-cP.json`, tệp đầy đủ
`TAFENG/full-cP.csv`): khách được xếp theo **mã băm SHA-256 của mã khách** (`TAFENG/customer-order.csv`,
mã băm tệp ghi trong manifest), và tập P% là ⌊P% · 32.266⌋ khách đầu theo thứ tự ấy, nên các tập lồng
nhau. Không lấy theo thứ tự dòng: dòng đi theo mã khách, mã khách đi theo thời gian khách vào, và có những
ngày tệp gốc chỉ có khách mã thấp, nên lấy theo dòng là lấy khách cũ. Mốc thời gian giữ nguyên hạng trên
toàn bộ dữ liệu, nên một chuỗi giống hệt nhau ở mọi tập chứa nó. Cách chia giữ nguyên bản đầy đủ: ngày
0..19 là phần gốc, ngày cuối là ngày cuối **của toàn bộ dữ liệu**, nên tập nào cũng có đúng 100 lô; ngày
không có sự kiện của tập con là lô rỗng, đếm trong manifest (`empty_increments`).
`datasets/check_subsets.py` tính lại mọi mã băm của tệp thứ tự, kiểm mỗi tập đúng là n khách đầu, các tập
lồng nhau từng dòng, và tập 100% trùng từng phần với `TAFENG/day-D19`.

## Chạy

```bash
python3 datasets/build_batches.py spmf --dataset SIGN --source-dir DIR \
    --release-manifest DIR/MANIFEST.sha256 --release v1.2.1-measured-quantity \
    --out ~/data-local/regular-topk-husp-incremental/splits --k 10 20 50 100
python3 datasets/build_batches.py retail --dataset ONLINE_RETAIL_II --source FILE --profile
python3 datasets/build_batches.py retail --dataset ONLINE_RETAIL_II --source FILE --w0 5 \
    --out ~/data-local/regular-topk-husp-incremental/splits --provenance "…"
python3 datasets/build_batches.py tafeng --release-dir DIR --release-manifest MANIFEST.sha256 \
    --release hausp-ub-v2-tafeng --source ta_feng_all_months_merged.csv --w0 19 \
    --out ~/data-local/regular-topk-husp-incremental/splits --provenance "…"
python3 datasets/build_batches.py tafeng … --w0 19 --percent 20 40 60 80 100 --out …   # tập con
python3 datasets/check_subsets.py --out ~/data-local/regular-topk-husp-incremental/splits
java -cp target/classes preprocessing.SplitCheck OUT/SIGN/full.csv OUT/SIGN/new-K100
```

Mỗi lần chia, công cụ tự kiểm rằng ghép phần gốc và các lô theo thứ tự cho lại đúng cơ sở dữ liệu
đầy đủ, và không ghi gì nếu kiểm hỏng. `SplitCheck` lặp lại phép kiểm ấy bằng chính mã Java đọc
dữ liệu (`SequenceBuilder.build` rồi `merge` từng lô). Phép kiểm đơn vị:
`cd datasets && python3 -m unittest batching.test_batching`.

## Số cho bài báo

`datasets/export_numbers.py --data ROOT` đọc manifest (và tệp `profile-*.json` mà lệnh `--profile` ghi cạnh manifest) rồi
ghi **mọi số mà mục dữ liệu của bài trích** vào `datasets/data-numbers.json`: số nguyên và tỉ lệ dạng tử/mẫu, không làm
tròn, kèm mã băm của mọi tệp đầu vào. Số của tập con theo thứ tự dòng (lý do bài nêu để không dùng cách ấy) được tính lại
từ các tệp phần của `TAFENG/day-D19`, sau khi đối chiếu mã băm từng tệp với manifest. `--check` thoát khác 0 khi tệp đã
cũ. Phía bài đọc tệp này bằng công cụ của mình (`paper/tools/`) để sinh macro và bảng; bài không gõ tay số nào.

Định dạng mỗi tệp phần: `customer_id,timestamp,item_id,quantity,unit_profit`, xuống dòng LF.

## Bộ không dùng, kèm lý do

| Bộ | Lý do |
|---|---|
| Chainstore, Foodmart (SPMF) | không có mã khách hàng (theo phiếu M02) |
| KOSARAK đầy đủ (990.002 chuỗi) | quá lớn; chủ nhiệm chốt dùng 10.000 chuỗi đầu (KOSARAK10K), cùng cỡ thực nghiệm của Pre-HUSPM |
| Olist Brazilian E-Commerce | tỉ lệ khách mua lại khoảng 3%, không đủ lần lặp để đo độ đều đặn |
| Instacart | không có giá, không tính được utility nếu không ghép bảng giá ngoài |
| The Complete Journey (đã dựng, `week-W11`, 91 lô) | **loại khỏi thực nghiệm (quyết định sau M05).** Không ngưỡng đều đặn nào cho Top-10 đầy ở mọi vòng trong giới hạn chạy: ρ = 20 để Top-10 không đầy ở 27/92 vòng; ρ = 30 thì cập nhật gia tăng vượt 1800 s ở vòng 77 và khai thác lại mất 509 s ở vòng 68, quá 600 s ở vòng 91 (máy phát triển; `results-invariant/m05-rho-calibration/`). Manifest và cách dựng giữ nguyên |
| Online Retail II dựng theo dòng hoá đơn hay theo khách × tháng (dự án 03) | dự án 03 đo: với ngưỡng cố định không có ngưỡng nào vừa chạy xong vừa cho mẫu; ở đây dựng lại theo hoá đơn và cả lịch sử khách hàng, rủi ro mật độ vẫn còn và phải đo lại bằng Top-k |
