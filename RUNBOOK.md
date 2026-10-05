# RUNBOOK — lệnh cho máy đo

Tệp này liệt kê CHÍNH XÁC các lệnh cần chạy trên máy đo để tái tạo mọi con số
trong `results/`. Nó tới máy đo **bằng git**, không bằng chép tay: chép tay
không để lại dấu vết nào nói lượt chạy đã dùng bản lệnh nào, nên con số sinh
ra sẽ không tra ngược được về đúng lần chạy đã báo cáo.

Mọi lượt chạy được **sinh** từ `experiments/campaign.json` bởi `tools/campaign.py`;
không viết tay danh sách lượt chạy. Muốn đổi bộ dữ liệu, mức ρ hay kịch bản thì
sửa tệp ấy (và commit), không sửa lệnh.

## Máy đo đã khai báo

**Dự kiến (chủ nhiệm khai 2026-10-01): Apple M2, 16 GB RAM.** Máy chạy lượt thực
nghiệm đầu tiên là máy đo của dự án và mọi lượt sau dùng đúng máy đó.

Khai một lần, trên chính máy đo:

```bash
python3 tools/run_and_record.py --print-host-id
```

Ghi chuỗi 12 ký tự in ra vào `results/MEASUREMENT_MACHINE.txt` (một dòng), commit
và đẩy. Bộ ghi **từ chối** ghi bất cứ thứ gì vào `results/` trên máy có mã khác,
và nói rõ ca nào: tệp không có, tệp rỗng, hay máy khác. Tên máy không được ghi
ra đâu cả, chỉ mã băm của nó. Bộ ghi tự ghi loại CPU, dung lượng RAM, hệ điều
hành và phiên bản Java vào `run_meta.json` của mỗi lượt.

Số liệu thời gian và bộ nhớ PHỤ THUỘC MÁY; các đại lượng dạng BỘ ĐẾM (top-k, số
nút, số lượt quét, số vòng khớp) thì không. Mỗi lượt chạy ghi HAI hồ sơ cùng mã
lượt chạy: bộ đếm vào `results-invariant/`, thời gian và bộ nhớ vào `results/`.

## Chuẩn bị (mỗi lần trước khi chạy)

```bash
git pull
mvn -o -q compile
```

Dữ liệu dựng theo `datasets/README.md` (mục "Chạy") vào
`~/data-local/regular-topk-husp-incremental/splits`, rồi kiểm từng byte với
manifest trong kho:

```bash
python3 datasets/check_splits.py --out ~/data-local/regular-topk-husp-incremental/splits
```

Trong lúc đo: **không chạy gì khác song song** (một lệnh `campaign.py run` tại một
thời điểm), cắm điện, và chạy dưới `caffeinate -dims` để máy không ngủ. Không
commit, không `git pull` giữa chừng: bộ điều phối dừng nếu commit đổi trong lúc
chạy, vì các lượt của một chiến dịch phải cùng một bản mã.

## Làm nóng môi trường

Trong mỗi tiến trình (một nhánh trên một ô), trước lần lặp đầu tiên, bộ chạy
chạy **đúng nhánh ấy trên vòng 0..5 của đúng chuỗi ấy** rồi bỏ kết quả, gọi
`System.gc()`, rồi mới đo. Số vòng làm nóng ở `experiments/campaign.json`
(`warmup_rounds`), và được ghi vào dòng tóm tắt của mỗi lượt (`warmupRounds=`).
Trước mỗi lần lặp, bộ chạy gọi `System.gc()` và ghi heap đang dùng
(`baseline_heap_mb`).

Thời gian một vòng chỉ gồm việc của nhánh: với khai thác lại, dựng cấu trúc từ
cơ sở dữ liệu tích luỹ và khai thác; với nhánh gia tăng, bước cập nhật. Đọc và
gộp lô dữ liệu là việc dữ liệu tới, không tính giờ; mọi phần được đọc vào bộ
nhớ trước vòng 0. Bộ nhớ là đỉnh heap đang dùng, lấy mẫu mỗi 20 ms.

## Số lần lặp tối thiểu

Chọn tự động theo thời gian của lần lặp đầu (cả chuỗi), `--reps auto`:

| Thời gian một lần chạy | Số lần lặp |
|---|---|
| < 1 giây | 15 |
| 1–10 giây | 10 |
| 10–120 giây | 5 |
| > 120 giây | 3 (phải nêu lý do trong bài) |

Các lần lặp sau phải ra **đúng** bộ đếm của lần đầu ở mọi vòng; lệch thì lượt chạy
thoát mã 4 và chiến dịch dừng.

## Trần thời gian và bộ nhớ

- Trần mỗi lần lặp (cả chuỗi 100 lô): `timeout_seconds` trong `campaign.json`. Quá
  trần thì vòng đang chạy ghi `DNF_TIME`, chuỗi dừng ở đó, lượt chạy thoát mã 3 và
  chiến dịch **chạy tiếp** ô sau. Ô DNF không bị bỏ khỏi bảng.
- Heap Java: `heap` trong `campaign.json` (12 GB cho máy 16 GB). Hết bộ nhớ thì vòng
  ấy ghi `DNF_MEMORY`.

## Lệnh chạy

Một kịch bản một lệnh, cùng một cặp cây kết quả. Lệnh nào đã có hồ sơ ở commit
hiện tại thì tự bỏ qua, nên chạy lại sau khi bị ngắt là an toàn.

**Số dùng cho bài lấy từ các nhánh của chiến dịch** (`campaign.py run`, cấu hình T3: cận PEU, không EUCS), **không** lấy từ
công cụ vi sai `checks.IncrementalAgainstScratch` ở cấu hình mặc định của nó (`full`: EUCS và cận nhìn trước). Công cụ ấy
để kiểm tính đúng và đếm; một số đếm của nó chỉ vào bài khi lượt chạy ghi rõ cấu hình `baseline` trong dòng lệnh.

```bash
python3 tools/campaign.py plan KB1
caffeinate -dims python3 tools/campaign.py run KB1 --invariant-into results-invariant/m05-campaign --timing-into results/m05-campaign
```

| kịch bản | trả lời câu hỏi | sẽ thành |
|---|---|---|
| KB1 | ngưỡng Top-k có thật sự giảm trên dữ liệu thật không (Online Retail II của nhóm, Ta-Feng), T2a sai bao nhiêu vòng, và thời gian T3 so với T2b | bảng số vòng ngưỡng giảm, số vòng sai và thời gian, theo bộ và ρ |
| KB2 | chi phí theo số lô K, giữ nguyên phần gốc và tổng phần tăng | hình thời gian theo K, mỗi bộ một khung |
| KB3 | ảnh hưởng của k và ρ | hình thời gian theo k, mỗi ρ một đường |
| KB4 | chi phí theo từng lô qua 100 lô | hình thời gian, bộ nhớ, cỡ cây, số bản ghi theo lô |
| KB5 | mỗi thành phần của cơ chế đóng góp bao nhiêu | bảng ablation |
| KB6 | khả năng mở rộng theo cỡ dữ liệu | hình thời gian theo phần trăm chuỗi đầu tệp Ta-Feng |

Thay `KB1` bằng `KB2` … `KB6`. Mọi kịch bản chỉ dùng cách chia thêm chuỗi mới (`new-K…`); bộ chạy từ chối lô nối
thêm vào chuỗi đã có.

Nhánh T3-hybrid **không** thuộc chiến dịch đợt này (quyết định sau M07): mô hình chi phí đăng ký trước không khớp. Mã
và phép kiểm của nó giữ nguyên; muốn chạy thì gọi bộ chạy bằng tay với `--arm T3-hybrid --hybrid-threshold τ`. The
Complete Journey đã bị loại; lý do ghi trong `campaign.json` và `datasets/README.md`.

### Điểm giao chi phí (sau KB2 và KB4)

Từ hồ sơ của nhánh T1 và T3, công cụ xuất theo từng vòng tỉ lệ chuỗi bị lô chạm |LDB|/n cùng thời gian hai nhánh, và
điểm giao theo quy tắc ghi đầu `tools/crossover.py` (viết trước chiến dịch). Kết quả có số thời gian của máy đo nên
ghi vào `results/`:

```bash
python3 tools/run_and_record.py --into results/m05-crossover --note "crossover, measurement campaign" -- python3 tools/crossover.py results-invariant/m05-campaign results/m05-campaign
``` Số hiệu bảng, hình trong bài do phía nội dung đặt;
tệp này gọi chúng bằng nội dung.

Một lượt của nhánh chính xác (mọi nhánh trừ T2a) mà khác khai thác lại ở bất kỳ
vòng nào thì lượt ấy thoát mã 1 và **chiến dịch dừng**: báo ngay, kèm hồ sơ của
lượt ấy (nó ghi vòng sai đầu tiên).

Một lượt của nhánh gia tăng có vòng mà một mặt hàng chuyển từ không đều đặn sang
đều đặn (cột `items_turned_regular` khác 0) thì thoát mã 5 và **chiến dịch dừng**:
chỉ thêm chuỗi mới vào cuối thì không khoảng cách nào ngắn lại, nên vòng ấy nghĩa
là mô hình tăng trưởng hoặc phần tính độ đều đặn sai ở đâu đó. Báo ngay.

## Cổng chi phí

Trước mỗi kịch bản, xem ước tính:

```bash
python3 tools/campaign.py estimate results-invariant/m05-rho-calibration ĐƯỜNG_DẪN_HỒ_SƠ_THỜI_GIAN_HIỆU_CHỈNH --trial-timing ĐƯỜNG_DẪN_HỒ_SƠ_THỜI_GIAN_CHẠY_THỬ
```

Ước tính dựng từ thời gian **đo trên máy phát triển** khi hiệu chỉnh ρ, theo mô
hình ghi trong hàm `estimate` của `tools/campaign.py`; nó chưa quy đổi về máy đo.
Cổng đang dùng: một kịch bản chỉ chạy khi chủ nhiệm đã duyệt ước tính của nó.
Sau lượt thật đầu tiên trên máy đo, đối chiếu thời gian đo được với ước tính của
đúng ô ấy để biết hệ số máy, rồi ước tính lại các kịch bản còn lại.

## Sau khi chạy

Kiểm độ phủ trước khi commit: mọi lượt kịch bản sinh ra phải có hồ sơ, mỗi tệp đủ vòng 0..K và đủ cột, tệp thời gian đi
cặp đủ số lần lặp. Lệnh thoát khác 0 nếu thiếu.

```bash
python3 tools/campaign.py status KB1 --invariant-into results-invariant/m05-campaign --timing-into results/m05-campaign
```

```bash
git add results results-invariant
git commit -m "Record: <kịch bản>"
git push
```
