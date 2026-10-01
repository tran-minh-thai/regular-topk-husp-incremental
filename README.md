# IRHUSP-Miner & IRHUSP-Rule

Khai thác **Top-k mẫu chuỗi hữu ích cao ĐỀU ĐẶN** và **luật tuần tự** sinh từ
các mẫu ấy, có **cập nhật gia tăng** khi cơ sở dữ liệu lớn lên.

Kho này chứa **mã nguồn**, **phần dựng dữ liệu**, **hiện vật đo** và **hướng
dẫn thiết lập** — đủ để một người khác chạy lại và đối chiếu từng con số. Sổ
ghi chép quá trình làm việc và bản thảo nằm ngoài kho.

## Bài toán

Cơ sở dữ liệu là tập **chuỗi giao dịch theo từng khách hàng**: mỗi khách hàng
một chuỗi, mỗi phần tử của chuỗi là các mặt hàng mua tại **một mốc thời gian**,
kèm số lượng và đơn giá.

Một mẫu chuỗi được chấm theo hai tiêu chí cùng lúc:

- **hữu ích** — tổng giá trị nó mang lại trên toàn cơ sở dữ liệu;
- **đều đặn** — nó xuất hiện **rải đều** dọc cơ sở dữ liệu chứ không dồn cục.
  Cụ thể: khoảng cách lớn nhất giữa hai lần xuất hiện liên tiếp, tính cả khoảng
  từ đầu cơ sở dữ liệu tới lần đầu và từ lần cuối tới cuối cơ sở dữ liệu.

Cơ sở dữ liệu **chỉ được chèn thêm** (append-only): mỗi lô cập nhật nối dài
chuỗi có sẵn hoặc thêm khách hàng mới, không bao giờ sửa hay xoá giao dịch cũ.
Toàn bộ phần gia tăng dựa trên giả định này.

## Hai thuật toán

### IRHUSP-Miner — `src/main/java/irhuspminer/`

Tìm Top-k mẫu bằng duyệt sâu trên cây ứng viên, cắt tỉa kết hợp **cận trên
utility** và **đều đặn**. Bản gia tăng cập nhật kết quả từ vòng trước:

- mẫu **không bị chạm** bởi lô cập nhật giữ nguyên utility và cận trên **chính
  xác**, không quét lại — chỉ hỏi lại độ đều đặn với cỡ cơ sở dữ liệu mới;
- mẫu **bị chạm** được quét lại trên cơ sở dữ liệu đã lớn;
- ứng viên **mới** chỉ tìm trong các mặt hàng mà lô cập nhật mang vào, nhưng
  một khi tìm thấy nút mới thì **toàn bộ cây con dưới nó** được duyệt đầy đủ;
- ngưỡng Top-k **có thể giảm** giữa hai vòng: một mẫu trong Top-k không xuất
  hiện thêm lần nào sẽ có khoảng biên cuối giãn ra khi thêm chuỗi, có thể mất
  tính đều đặn và rời Top-k. Vì vậy sàn cắt tỉa **không** lấy ngưỡng vòng
  trước, mà lấy utility lớn thứ k' (mặc định k' = k) trong các nút đang theo
  dõi còn đều đặn trên cơ sở dữ liệu mới — không bao giờ vượt ngưỡng thật;
- mỗi nút (và gốc) ghi **cận lớn nhất của các con bị cắt theo cận utility**.
  Khi sàn hạ xuống tới giá trị ấy, các con chưa theo dõi của nút được mở rộng
  lại trên toàn bộ tập mặt hàng; nếu chưa tới thì giá trị được mang sang vòng
  sau.

**Ngưỡng đều đặn là một số chuỗi cố định**, giống nhau ở mọi vòng (không tính
theo tỉ lệ số chuỗi). Mọi lập luận gia tăng về độ đều đặn dựa vào điều này, nên
bản gia tăng **từ chối** kết quả vòng trước được khai thác với ngưỡng khác.

Độ đều đặn được tính **lười** — tính lại tại thời điểm hỏi, không đóng băng —
vì một mẫu có thể xấu đi chỉ do cơ sở dữ liệu dài thêm, dù nó không xuất hiện
thêm lần nào.

**Hai lõi tĩnh.** `IrhuspMinerStatic` tính mọi đại lượng thẳng từ định nghĩa
(liệt kê mọi cách nhúng), nên kiểm được nhưng chậm; nó là **bộ đối chiếu**.
`fastcore/FastTopKMiner` chuyển từ lõi ngưỡng cố định của
[rhuspm-miner](https://github.com/tran-minh-thai/rhuspm-miner) (bố trí CSR, cơ
sở dữ liệu chiếu ba mảng, EUCS, cận PEU/TSU/LA-PEU) sang Top-k với ngưỡng
tăng dần: mọi phép so dùng ngưỡng hiện hành, không lọc toàn cục theo ngưỡng,
và mọi lần cắt ghi dưới nút cha một cận **không phụ thuộc ngưỡng**, để vòng
gia tăng sau dùng được. Mười sáu tổ hợp cờ đều phải trả về cùng Top-k với bộ
đối chiếu.

**Bản gia tăng nhanh.** `fastcore/FastIncrementalMiner` chạy đúng bốn bước của
bản gia tăng định nghĩa trên bố trí của lõi nhanh, và giữ trạng thái qua các
vòng: cơ sở dữ liệu tăng dần (`GrowingDatabase`: hàng của chuỗi ghi nối, mã mặt
hàng dày đặc, chỉ mục ngược, SWU và giá trị đồng xuất hiện duy trì theo lô), cây
theo dõi với utility, cận và danh sách xuất hiện của từng nút, và các bản ghi
nhánh bị cắt. Mỗi bước chỉ đọc phần lập luận cần:

- bước A đi xuống cây mang theo phép chiếu **trên chuỗi bị chạm**; nút có phép
  chiếu rỗng thì cả cây con không bị chạm, không đọc gì; nút bị chạm được cập
  nhật bằng hiệu số (bỏ đóng góp của bản cũ, cộng của bản mới — bản cũ là tiền
  tố của bản mới nên đọc được từ cùng các hàng);
- bước C chỉ đọc chuỗi không đổi khi chỉ mục ngược cho thấy có chuỗi chứa cả mẫu
  cha lẫn mặt hàng mới, và cận tính không cần đọc chúng chưa đủ để cắt;
- trước mọi phép chiếu, ứng viên bị cắt nếu tập chuỗi có thể chứa nó đã không
  đều đặn: tập chuỗi chứa hai mặt hàng của nó, hoặc chứa nút cha và mặt hàng mới.

Mọi lựa chọn trong `FastIncrementalMiner.Options` không làm đổi Top-k; điều đó
được kiểm sau từng vòng.

Dưới cận nhìn trước, nhánh bị cắt tại ngưỡng cắt c được ghi min(PEU, c): cận
nhìn trước chỉ tính mặt hàng đều đặn có SWU ≥ c, nên c chặn trên mọi hậu duệ mà
mọi mặt hàng đều đặn lúc cắt. Bước D dựa vào giá trị ấy được; bước C chỉ dùng nó
làm cận phần chuỗi không đổi khi chưa có mặt hàng nào chuyển từ không đều đặn sang
đều đặn kể từ lúc cắt (phản ví dụ khi bỏ điều kiện này: `LookAheadRecordTest`).

`FastIncrementalMiner.Update` chọn quy tắc cập nhật: nhận biết ngưỡng giảm (mặc
định, chính xác ở mọi vòng), giữ ngưỡng vòng trước (phương án so sánh ngây thơ,
sai được khi ngưỡng giảm), hoặc giữ ngưỡng vòng trước nhưng khai thác lại từ đầu
khi một mẫu Top-k cũ mất tính đều đặn (chính xác). Ba quy tắc dùng chung một mã,
chỉ khác ở sàn cắt và bước D. `setRemineAboveTouchedFraction(τ)` làm bộ khai thác thích nghi (nhánh T3-hybrid): vòng
nào có tỉ lệ chuỗi bị lô chạm trên số chuỗi sau lô vượt τ thì khai thác lại từ đầu bằng phép tìm của vòng 0 (dựng lại
cây và bản ghi), các vòng khác cập nhật; cả hai đường đều chính xác.

**Bộ chạy thực nghiệm.** `experiments/ExperimentRunner` chạy một nhánh (`Arm`)
trên một chuỗi lô và ghi hai tệp: một dòng bộ đếm mỗi vòng (Top-k, mã băm Top-k
theo thứ tự xếp hạng, có khớp khai thác lại không) vào hồ sơ trong
`results-invariant/`, và một dòng thời gian, bộ nhớ mỗi vòng mỗi lần lặp vào hồ sơ
đi cặp. Chỉ việc của nhánh được tính giờ; đọc và gộp lô thì không. Danh sách lượt
chạy sinh từ `experiments/campaign.json` bởi `tools/campaign.py`; lệnh cho máy đo ở
`RUNBOOK.md`.

### IRHUSP-Rule — `src/main/java/irhusprule/`

Từ mỗi mẫu Top-k có từ hai itemset trở lên, tách tại mọi **vị trí tách** để
sinh luật `X ⇒ Y`, giữ `X` và `Y` dưới dạng **mẫu con** (không gộp phẳng).

Mỗi luật giữ bốn **đại lượng đếm** — số chuỗi chứa mẫu nguồn, chứa `X`, chứa
`Y`, và utility của mẫu nguồn — và **bảy độ đo đều là công thức O(1)** trên bốn
số ấy: support, confidence, utility, lift, conviction, all-confidence,
Kulczynski. Nhờ vậy duy trì gia tăng chỉ còn là duy trì các con số đếm.

Khi cơ sở dữ liệu lớn lên: utility và số chuỗi chứa mẫu nguồn cùng `X` đọc
thẳng từ cây đã cập nhật; chỉ số chuỗi chứa `Y` phải tự duy trì, bằng cách quét
**riêng các chuỗi được nối dài** và cộng thêm **xuất hiện thực sự mới** — một
chuỗi vừa được nối dài vừa đã chứa `Y` từ trước không được đếm lần thứ hai.

## Xây dựng và chạy kiểm thử

Cần JDK 11 trở lên và Maven.

```bash
mvn test
```

Bộ kiểm gồm bốn lớp bằng chứng, cố ý khác nhau về nguồn đối chiếu:

| kiểu | đối chiếu với cái gì |
|---|---|
| số liệu công bố | tái hiện các giá trị in trong công trình được kế thừa |
| ví dụ tính tay | dựng cơ sở dữ liệu sao cho kết quả trùng ví dụ đã tính tay |
| đối chiếu vi sai | bản có cắt tỉa so với bản vét cạn; bản gia tăng so với sinh lại từ đầu, **so chính xác, không dung sai** |
| theo định nghĩa | tính lại đối tượng từ định nghĩa rồi so — bắt được lỗi nằm trên **đường đi chung** mà đối chiếu vi sai không bắt được |

## Cấu trúc

```
.
├── pom.xml                       Maven, Java 11, JUnit 5
├── src/main/java/
│   ├── preprocessing/            đọc giao dịch, dựng chuỗi theo khách hàng, chia lô
│   │   ├── io/                   TransactionRecord, TransactionReader
│   │   ├── model/                ItemUtility, Element, QSequence, SequenceDatabase
│   │   ├── SequenceBuilder       build() từ đầu và merge() gia tăng
│   │   └── BatchSplitter         chia lô theo tỉ lệ hoặc theo mốc thời gian
│   ├── irhuspminer/
│   │   ├── regularity/           Occ(P) và độ đều đặn tính lười
│   │   ├── utility/              Pattern, SequenceUtility (utility, cận trên, PEU)
│   │   ├── IrhuspMinerStatic     khai thác tĩnh + Expand
│   │   ├── IrhuspMinerIncremental  cập nhật gia tăng
│   │   ├── MiningResult          Top-k + ngưỡng cuối + cây sống sót + cận nhánh bị cắt
│   │   ├── MinerWorkCounters     bộ đếm công việc, không phụ thuộc máy
│   │   ├── fastcore/             lõi Top-k nhanh: tĩnh (FastTopKMiner) và gia tăng (FastIncrementalMiner,
│   │   │                         GrowingDatabase, IncrementalStatistics)
│   │   ├── CandidateNode, LdbPartition
│   ├── checks/                   công cụ đọc dữ liệu đã chia lô: so từng vòng với khai thác lại, thăm dò bộ lọc,
│   │                             hiệu chỉnh ngưỡng đều đặn (RegularityCalibration)
│   ├── experiments/              bộ chạy thực nghiệm: một nhánh trên một chuỗi lô, hai tệp kết quả
│   └── irhusprule/
│       ├── SequentialRule        luật + bốn đại lượng đếm + bảy độ đo
│       ├── IrhuspRuleMiner       sinh toàn bộ tập luật từ đầu
│       ├── IrhuspRuleIncremental duy trì khi cơ sở dữ liệu lớn lên
│       ├── RuleId, RuleSet, RuleWorkCounters
│       └── RuleThresholds, RuleFilter, RuleReport
├── src/test/java/                JUnit 5, phản chiếu cấu trúc trên
├── datasets/                     script dựng dữ liệu + manifest checksum
├── experiments/campaign.json     bộ dữ liệu, mức ρ đã hiệu chỉnh, kịch bản KB1–KB6
├── tools/                        công cụ kiểm tra và ghi lại lượt chạy
├── RUNBOOK.md                    lệnh chạy trên máy đo, đi theo git
├── results/                      đo THỜI GIAN — chỉ ghi từ máy đo đã khai
├── results-probe/                đo thăm dò trên máy phát triển
└── results-invariant/            đại lượng dạng BỘ ĐẾM — máy nào đo cũng dùng được
```

### Ba cây kết quả, tách bằng THƯ MỤC

Tách bằng thư mục chứ không bằng một cột `is_probe`: cột thì lọc được, mà lọc
thì quên được.

| cây | chạy ở đâu | có cột thời gian |
|---|---|---|
| `results-probe/` | máy nào cũng được | **không** — thiếu cột thì không ai trích nhầm được |
| `results/` | **chỉ máy đo đã khai trong RUNBOOK.md** | có |
| `results-invariant/` | máy nào cũng được | không — bộ đếm không phụ thuộc máy |

Mỗi lượt chạy ghi kèm `run_meta.json`: lệnh nguyên văn, commit, **trạng thái
cây làm việc**, môi trường. Một mã băm commit ghi từ cây còn sửa dở mô tả mã
**chưa từng chạy**, nên trạng thái ấy được ghi ra chứ không giả định là sạch.

## Định dạng dữ liệu vào

Mọi script chuyển đổi phải xuất ra CSV đúng các cột sau trước khi đưa vào
`SequenceBuilder` (dòng đầu là header, tự nhận biết và bỏ qua):

```
customer_id,timestamp,item_id,quantity,unit_profit
```

`unit_profit` phải **dương**. Cận trên utility dùng để cắt tỉa (TSU) coi phần
utility còn lại bằng 0 là "không còn gì để mở rộng"; khi có mặt hàng đơn giá 0,
cận ấy có thể nhỏ hơn utility của chính mẫu, và việc cắt tỉa — tĩnh lẫn gia
tăng — không còn chính xác.

## `tools/`

| công cụ | việc |
|---|---|
| `check_source_language.py` | tệp mã phải tiếng Anh; không tệp nào được trích tới tài liệu ngoài kho. Thoát khác 0 khi vi phạm |
| `verify_rule_tests_reject_faults.py`, `verify_miner_tests_reject_faults.py`, `verify_fastcore_tests_reject_faults.py`, `verify_fastincremental_tests_reject_faults.py`, `verify_dataset_tests_reject_faults.py` | tiêm lỗi vào chính mã sản xuất (phần luật, phần khai thác mẫu) và đòi bộ kiểm phải đỏ ở từng ca; báo tên các phép kiểm đã đỏ. Phần chung nằm ở `fault_injection.py` |
| `run_and_record.py` | chạy một lệnh và ghi lại lệnh, commit, trạng thái cây, môi trường (kèm mã băm tên máy, CPU, RAM), đầu ra. Với `--timing-into`, ghi thêm một hồ sơ thời gian đi cặp cùng mã lượt chạy; cây `results/` chỉ nhận khi máy là máy đo đã khai trong `results/MEASUREMENT_MACHINE.txt`. **Từ chối chạy** ngoài kho git; **che số thời gian** khi ghi vào cây bất biến theo máy; **không ghi đường dẫn tuyệt đối** của máy (thay bằng chỗ giữ chỗ, có đếm) |
| `summarize_incremental_counters.py` | tóm tắt bộ đếm theo vòng của các lượt `IncrementalAgainstScratch` đã ghi: số vòng khác khai thác lại, lượt đọc của bước A so với cỡ phần bị chạm (cỡ LDB lấy từ manifest), lượt đọc chuỗi không đổi khi bật và tắt chiến lược LDB/NDB. **Từ chối** hồ sơ từ nhiều bản biên dịch hoặc từ cây bẩn. Thoát khác 0 khi có vòng khác hoặc vượt cận |
| `campaign.py` | chọn ba mức ρ mỗi bộ từ hồ sơ hiệu chỉnh theo quy tắc ghi trong mã, in và chạy các lượt của một kịch bản (khai thác lại chạy trước trong mỗi ô; bỏ qua lượt đã có hồ sơ ở cùng commit; dừng khi nhánh chính xác khác khai thác lại, khi kết quả không lặp lại được, hoặc khi commit đổi giữa chừng), ước tính chi phí. Kiểm bằng `test_campaign.py`, tiêm lỗi bằng `verify_campaign_tests_reject_faults.py` |
| `verify_runner_tests_reject_faults.py` | tiêm lỗi vào bộ chạy thực nghiệm: ghi nhầm nhánh, so Top-k chỉ theo tập, bỏ vòng 0, tính cả thời gian nạp dữ liệu, và ba lỗi khác |
| `check_artifact_provenance.py` | mọi hiện vật phải trỏ tới một commit **có thật và còn tồn tại**, khai trạng thái cây, và cây bất biến theo máy **không chứa số thời gian**. Thoát khác 0 khi vi phạm |

```bash
python3 tools/check_source_language.py --path .
python3 tools/check_artifact_provenance.py
python3 tools/verify_rule_tests_reject_faults.py
python3 tools/run_and_record.py --into results-invariant/test-suite -- mvn -o test
```

Chạy mọi thứ qua `run_and_record.py`, **kể cả lượt chạy thử nhanh** — đó chính
là lượt hay sinh ra con số được trích lại về sau. Sau bất kỳ lần viết lại lịch
sử git nào, chạy `check_artifact_provenance.py`: mã băm commit ghi trong hiện
vật **không tự cập nhật**, và một hiện vật trỏ tới commit không còn tồn tại thì
không tra ngược được.

`.gitattributes` tắt chuẩn hoá xuống dòng cho cả ba cây kết quả, để byte của
hiện vật giữ nguyên qua checkout trên mọi hệ điều hành.

## Phạm vi có chủ định

Cả hai thuật toán ưu tiên **đúng đắn kiểm chứng được** trước, tối ưu sau:

- các đại lượng utility liệt kê **mọi phép nhúng** của mẫu trong chuỗi, đúng
  định nghĩa nhưng chưa dùng cách mang vị trí mở rộng tiến dần qua từng bước;
- khi phát hiện một nút mới, toàn bộ cây con dưới nó được quét lại đầy đủ,
  thay vì dùng các trường phụ để tránh quét phần không đổi.

Kết quả **đúng** trong cả hai trường hợp, và có kiểm chứng; phần tối ưu là bước
kế tiếp.
