# code/ — IRHUSP-Miner & IRHUSP-Rule

Đây là kho mã nguồn (git repo) của đề tài **"Khai thác gia tăng Top-k mẫu chuỗi
và luật hữu ích cao đều đặn cho phân tích khách hàng"**. Toàn bộ thư mục này
là ranh giới công bố: đẩy = `git push`, không có bước lọc thủ công nào trước
khi đẩy. Kho không chứa gì phải lọc — không bản thảo, không hiện vật cần che,
không sổ nội bộ — nên cái cổng "nội dung bài có lọt không" đơn giản là không
tồn tại.

## Hai thuật toán

- **IRHUSP-Miner** (`src/main/java/irhuspminer/`) — khai thác chính xác Top-k mẫu chuỗi
  hữu ích cao đều đặn (regular high-utility sequential pattern), cập nhật gia
  tăng khi cơ sở dữ liệu tăng trưởng, không khai thác lại từ đầu.
- **IRHUSP-Rule** (`src/main/java/irhusprule/`) — sinh và duy trì luật tuần tự
  (sequential rule) mang trọng số lợi ích từ tập mẫu do IRHUSP-Miner sinh ra,
  kèm 4 độ đo diễn giải: lift, conviction, all-confidence, Kulczynski.

Nền tảng cài đặt: Java trên thư viện SPMF (để tái sử dụng cấu trúc dữ liệu cơ
bản và bảo đảm khả năng đối sánh công bằng với các thuật toán liên quan).

## Cấu trúc thư mục

```
code/
├── pom.xml               dự án Maven (Java 11, JUnit 5 cho test)
├── src/
│   ├── main/java/
│   │   ├── preprocessing/    Mô-đun 1: đọc giao dịch, dựng q-sequence, chia lô — ĐÃ CÀI
│   │   │   ├── io/               TransactionRecord, TransactionReader (đọc CSV chuẩn)
│   │   │   ├── model/            ItemUtility, Element, QSequence, SequenceDatabase
│   │   │   ├── SequenceBuilder   build() từ đầu + merge() gia tăng, không mine lại
│   │   │   └── BatchSplitter     chia lô theo % hoặc theo mốc thời gian tường minh
│   │   ├── irhuspminer/      IRHUSP-Miner — khai thác TĨNH và GIA TĂNG — ĐÃ CÀI
│   │   │   ├── regularity/       Occ(P)/reg(P) tính LƯỜI — tính lại theo yêu cầu, không đóng băng:
│   │   │   │                     OccurrenceIndex, PeriodMultiset, GlobalDatabaseSize,
│   │   │   │                     RegularityTracker (InsertOccurrence O(log m))
│   │   │   ├── utility/          các đại lượng utility/TSU/PEU theo định nghĩa của công trình
│   │   │   │                     được kế thừa: Pattern, SequenceUtility (u_SD, TSU_SD, PEU_D)
│   │   │   ├── CandidateNode     một nút trong cây ứng viên (mẫu + TSU_SD + u_SD + Occ/reg)
│   │   │   ├── IrhuspMinerStatic  khai thác TĨNH + Expand, cắt tỉa kết hợp TSU và đều đặn;
│   │   │   │                     mineFull() trả về cả "cây sống sót" + theta cuối (MiningResult)
│   │   │   ├── MiningResult       gói kết quả một vòng: topK + thetaFinal + cây sống sót
│   │   │   ├── LdbPartition       phân hoạch chuỗi ĐƯỢC CHẠM / KHÔNG CHẠM bởi lô cập nhật
│   │   │   └── IrhuspMinerIncremental  cập nhật GIA TĂNG — ĐÃ CÀI, xem "Trạng thái"
│   │   └── irhusprule/       IRHUSP-Rule — sinh và duy trì luật — ĐÃ CÀI (CỔNG 2)
│   │       ├── SequentialRule    luật X⇒Y + 4 đại lượng đếm + 7 độ đo O(1); chặn vi phạm bao hàm
│   │       ├── RuleId, RuleSet   định danh (mẫu nguồn, vị trí tách) và tập luật kèm n
│   │       ├── IrhuspRuleMiner   sinh toàn bộ tập luật từ đầu từ Top-k + cây ứng viên
│   │       ├── IrhuspRuleIncremental  duy trì khi CSDL tăng trưởng; chỉ quét chuỗi được nối dài
│   │       ├── RuleWorkCounters  bộ đếm bất biến theo máy về loại/khối lượng công việc đã làm
│   │       └── RuleThresholds, RuleFilter, RuleReport  lọc, xếp hạng, báo cáo giải thích
│   └── test/java/
│       ├── preprocessing/    JUnit 5 cho toàn bộ Mô-đun 1
│       ├── irhuspminer/      JUnit 5: đối chiếu với số liệu ĐÃ CÔNG BỐ của công trình kế thừa;
│       │                     đối chiếu vi sai khai thác TĨNH với một bộ vét cạn độc lập;
│       │                     và đối chiếu khai thác GIA TĂNG với khai thác lại từ đầu
│       └── irhusprule/       JUnit 5: ví dụ số tính tay, đối chiếu vi sai luật gia tăng với
│                             sinh lại từ đầu, bất biến bao hàm/phép tách, lọc và báo cáo
├── tools/                công cụ đọc HIỆN VẬT (không đọc bản thảo) — xem 4.3.0c
│   ├── run_and_record.py           vỏ bọc chạy-và-ghi: lệnh, commit, trạng thái cây, môi trường
│   ├── check_source_language.py    chặn tiếng Việt và số hiệu bản thảo lọt vào mã (thoát ≠ 0)
│   └── verify_rule_tests_reject_faults.py  tiêm lỗi để chứng minh bộ kiểm bác bỏ được
├── datasets/             script tải/dựng dữ liệu + manifest checksum, KHÔNG chứa dữ liệu lớn
├── results-probe/        kết quả đo trên máy PHÁT TRIỂN — KHÔNG có cột thời gian/bộ nhớ
├── results/              kết quả đo THỜI GIAN — chỉ từ máy đo đã khai báo trong bài
├── results-invariant/    kết quả dạng bộ đếm — bất biến theo máy, đo ở đâu cũng được
└── RUNBOOK.md            lệnh chạy trên máy đo, đi theo git
```

Định dạng CSV chuẩn mà mọi script chuyển đổi dataset (Chainstore, Foodmart,
Dunnhumby, UCI Online Retail II) phải xuất ra trước khi đưa vào
`SequenceBuilder`: `customer_id,timestamp,item_id,quantity,unit_profit` (dòng
đầu là header, tự động bỏ qua nếu phát hiện).

Ba cây kết quả tách theo THƯ MỤC (không tách bằng cột `is_probe`), theo đúng
cùng một nguyên tắc: cột thì lọc được, mà lọc thì quên được. `results-probe/`
KHÔNG được có cột thời gian và bộ nhớ — thiếu cột thì không ai trích nhầm
được, dù có muốn; `results/` chỉ ghi từ máy đo đã khai; `results-invariant/`
(số lượng kết quả, số nút duyệt, kích thước cấu trúc dữ liệu…) đo máy nào
cũng dùng được.

## Baseline ba tầng

| Tầng | Vai trò | Thuật toán |
|---|---|---|
| 1 | Khai thác lại từ đầu (cận trên chi phí) | TKUS [12] · regular HUSP [1] · HUSRM [6] |
| 2 | Khai thác gia tăng hiện có (đối thủ trực tiếp) | IncUSP-Miner+ [2] · Pre-HUSPM [16] · US-Rule [7] |
| 3 | Đề xuất | IRHUSP-Miner · IRHUSP-Rule |

Mọi cấu hình ở cả ba tầng, kể cả baseline, phải triển khai trên CÙNG một bộ
cấu trúc dữ liệu, chỉ khác cờ bật/tắt. Nếu không, phần chênh lệch đo được có
thể đến từ chất lượng CÀI ĐẶT chứ không từ THUẬT TOÁN, và không có cách nào
tách hai thứ ấy ra sau khi đã đo.

## Trạng thái

Mô-đun 1 (tiền xử lý) đã cài đặt và có test: đọc giao dịch CSV, dựng
q-sequence theo khách hàng (gộp đúng các mục hàng trùng timestamp thành một
element), và chia lô mô phỏng CSDL tăng trưởng (theo % hoặc theo mốc thời
gian). Bất biến quan trọng nhất — `merge` gia tăng liên tiếp cho đúng nội
dung như `build` lại từ đầu — có test riêng xác nhận.

**IRHUSP-Miner — khai thác TĨNH đã cài đặt và kiểm chứng**
(gói `irhuspminer/`, viết sau khi CỔNG 1 — mô hình hình thức và chứng minh —
đã xong, theo đúng thứ tự chứng minh trước, cài đặt sau):
- `regularity/`: tính `reg(P)` theo kiểu LƯỜI — tính lại tại thời điểm gọi,
  không đóng băng — cộng `InsertOccurrence` O(log m). Kiểm chứng bằng ca then
  chốt: một mẫu có thể xấu đi độ đều đặn CHỈ vì CSDL dài thêm, dù nó không
  xuất hiện thêm lần nào; giá trị đóng băng sẽ báo sai đúng ở ca ấy. Cộng 100
  phép thử ngẫu nhiên đối chiếu với tính lại từ đầu theo đúng định nghĩa.
- `utility/`: cài đặt trực tiếp Định nghĩa 1-16 của Wang & Huang 2018 (utility,
  TSU, PEU). Kiểm chứng ĐỘC LẬP bằng cách tái hiện đúng 16 giá trị số công bố
  trong chính bài báo gốc (Bảng 1, Ví dụ 3.1) — kể cả hai nhánh rẽ khác nhau
  của công thức TSU cho mẫu độ dài ≥ 2 (Định nghĩa 16).
- `IrhuspMinerStatic`: duyệt sâu + Expand, cắt tỉa kết hợp cận TSU và đều
  đặn. Kiểm chứng bằng đối chiếu vi sai với một bộ khai thác vét cạn hoàn
  toàn độc lập (KHÔNG cắt tỉa gì, chỉ dừng ở điều kiện an toàn tuyệt đối
  "mẫu không xuất hiện ở đâu thì mọi mở rộng của nó cũng không") trên 25 tổ
  hợp (k, maxReg) — phát hiện và sửa một lỗi phá hoà (tie-break) không xác
  định trong chính lượt kiểm chứng này.

**IRHUSP-Miner — cập nhật GIA TĂNG đã cài đặt và kiểm chứng** (gói
`irhuspminer/`: `MiningResult`, `LdbPartition`, `IrhuspMinerIncremental`):
- Thiết kế hai bước theo đúng lập luận đúng đắn đã xây dựng trước khi viết mã
  (CỔNG 1): (1) cập nhật các mẫu ĐÃ theo dõi từ vòng trước — mẫu "không chạm"
  bởi ΔSD giữ nguyên u_SD/TSU_SD CHÍNH XÁC (không quét lại), chỉ truy vấn lại
  `reg()` với n mới; mẫu "có chạm" được quét lại toàn bộ SD' (an toàn, đúng
  nhưng chưa tối ưu); (2) phát hiện ứng viên MỚI, giới hạn ở mặt hàng xuất
  hiện trong LDB, xuất phát từ các nút "có chạm" đã theo dõi — một khi tìm
  thấy nút mới, toàn bộ cây con dưới nó được duyệt ĐẦY ĐỦ (dùng lại
  `IrhuspMinerStatic.expand`, không giới hạn mặt hàng nữa).
- **PHẠM VI CÓ CHỦ ĐỊNH**: KHÔNG cài đặt trường phụ `LMTSU`/Chiến lược 2-6 của
  Wang & Huang để tránh quét NDB khi phát hiện nút mới — ở đây mỗi khi phát
  hiện nút mới, toàn bộ cây con dưới nó được quét lại đầy đủ trên SD'. Kết quả
  ĐÚNG (đã kiểm chứng) nhưng CHƯA tối ưu bằng thuật toán gốc cho nhánh này.
- Kiểm chứng bằng đối chiếu vi sai với chính tiêu chí định nghĩa ra bài
  toán: khai thác gia tăng PHẢI cho Top-k khớp tuyệt đối với khai thác lại
  từ đầu trên CSDL đã tăng trưởng. Bao
  gồm các kịch bản: nối dài chuỗi khách hàng có sẵn, thêm khách hàng hoàn
  toàn mới, mặt hàng chưa từng xuất hiện xuất hiện lần đầu qua ΔSD, quét
  ngẫu nhiên, và — quan trọng nhất — NHIỀU vòng gia tăng liên tiếp
  (SD→SD1→SD2→SD3, mỗi vòng dùng kết quả của vòng gia tăng TRƯỚC chứ không
  phải luôn từ một lượt khai thác "sạch"). Kịch bản nhiều vòng liên tiếp đã
  PHÁT HIỆN một lỗi thực sự trong quá trình phát triển: nhầm lẫn giữa "ngưỡng
  tham gia heap Top-k của vòng hiện tại" (phải bắt đầu từ 0, giống hệt Thuật
  toán 1) và "ngưỡng cắt tỉa TSU an toàn đã biết trước" (= theta_final của
  vòng trước, dùng để cắt tỉa sớm nhưng KHÔNG được dùng để loại một mẫu khỏi
  heap) — gán nhầm hai vai trò làm một sẽ loại oan những mẫu hợp lệ khỏi
  Top-k của vòng sau. Đã sửa bằng cách tách hai đại lượng này (xem Javadoc
  của `IrhuspMinerIncremental`); toàn bộ 208 kiểm tra (bao gồm kịch bản nhiều
  vòng liên tiếp) khớp tuyệt đối sau khi sửa.

**Còn mở**: tích hợp đầy đủ trường phụ `LMTSU`/`PEU(t,s)` theo đúng Chiến
lược 2-6 của Wang & Huang cho nhánh phát hiện ứng viên mới của bản gia tăng
(phạm vi có chủ định, xem trên); hiệu năng của `IrhuspMinerStatic`/`IrhuspMinerIncremental`
hiện quét lại toàn bộ CSDL/toàn bộ subtree khi cần (đúng theo định nghĩa
nhưng chưa tối ưu — chưa dùng projected-DB/extension-position kiểu bài gốc);
và benchmark độ phức tạp `O(E log M)` của `RegularityTracker` mới chạy trên
dữ liệu tổng hợp (synthetic), chưa trên dữ liệu thực của mục Thực nghiệm.

Java trên thư viện SPMF (tái sử dụng cấu trúc dữ liệu cơ bản, bảo đảm đối
sánh công bằng) sẽ được tích hợp khi bắt đầu benchmark thực nghiệm so với
baseline, không cần cho việc kiểm chứng đúng đắn ở giai đoạn này.

**IRHUSP-Rule (tầng luật) — CỔNG 1 (mô hình hình thức + chứng minh) đã
xong trong bản thảo; CỔNG 2 (cài đặt + kiểm chứng) ĐÃ XONG,
gói `irhusprule/`.** Phần CỔNG 1 chốt các nội dung sau:
- Trích xuất luật `r_{t,p}: X⇒Y` từ mẫu `t` đã có trong `TopK_SD` của
  IRHUSP-Miner (tách tại vị trí `p`, giữ `X`, `Y` dưới dạng `Pattern` con —
  không gộp phẳng — để tái dùng nguyên vẹn `SequenceUtility.occursIn` và
  `uDatabase` đã có, không cần cài đặt mới cho ba độ đo cơ bản `support`,
  `confidence`, `utility`). Đã chứng minh `confidence ∈ [0,1]` hình thức
  và ghi rõ đây là một thu hẹp có chủ
  định so với định nghĩa "xuất hiện rải rác" tổng quát của RuleGrowth/HUSRM
  hợp lý vì luật luôn sinh từ mẫu đã khai thác.
- Bốn độ đo diễn giải (lift, conviction, all-confidence, Kulczynski) — công
  thức đã đối chiếu độc lập với hai nguồn (mhahsler/arules,
  Tan-Kumar-Srivastava) và khớp đúng ví dụ số đã tính tay.
- Thủ tục duy trì luật GIA TĂNG (tái dùng phân hoạch chuỗi được-chạm /
  không-chạm đã có) kèm phát biểu đúng đắn TUYỆT ĐỐI của nó, chứng minh trực
  tiếp từ bổ đề đơn điệu của phép chứa mẫu dưới tăng trưởng chỉ-chèn-thêm —
  không phụ thuộc vào một chứng minh hình thức riêng cho toàn bộ phần khai
  thác gia tăng.
- Cơ chế lọc/xếp hạng + báo cáo giải thích mới ở
  mức thiết kế, không cần chứng minh (không có rủi ro âm/dương tính giả).

**CỔNG 2 của IRHUSP-Rule đã cài đặt và kiểm chứng** (gói `irhusprule/`, 9 lớp
mã nguồn + 4 lớp kiểm thử). Toàn bộ kho mã — **39/39 tệp Java**, kể cả phần
viết trước — nay viết bằng tiếng Anh và KHÔNG mang số hiệu mục/định lý của bản
thảo; `tools/check_source_language.py --path src` báo **0 phát hiện** và thoát
khác 0 nếu có vi phạm (xem nhật ký ngày 2026-09-03 về cách kiểm lượt dọn ấy
bằng phép so mã byte):

- `SequentialRule` — một luật `r_{t,p}: X⇒Y` kèm BỐN đại lượng đếm mà mọi độ
  đo là hàm của chúng: `|Occ(t)|`, `|Occ(X)|`, `|Occ(Y)|`, `u(t)`, cộng `n` và
  `reg(t)`. Bảy độ đo (support, confidence, utility, lift, conviction,
  all-confidence, Kulczynski) đều là công thức O(1) trên bốn số ấy — đó chính
  là điều làm cho việc duy trì gia tăng chỉ còn là duy trì các con số đếm.
  Hàm dựng CHẶN vi phạm bao hàm `Occ(t) ⊆ Occ(X) ∩ Occ(Y)`, nên một số đếm
  tính nhầm phiên bản CSDL sẽ ném lỗi ngay thay vì trôi vào bảng kết quả.
  Quy ước conviction: `+∞` khi confidence đúng bằng 1, `NaN` (không xác định)
  ở ca suy biến confidence=1 VÀ support(Y)=1 — cả hai nhánh quyết định trên
  SỐ ĐẾM NGUYÊN, không so sánh dấu phẩy động.
- `IrhuspRuleMiner` — sinh toàn bộ tập luật từ đầu: `|Occ(t)|`/`u(t)` lấy
  thẳng từ nút đã khai thác; `|Occ(X)|` tra trong cây ứng viên (X luôn là nút
  tổ tiên của t, vì `Pattern.parent()` bỏ mặt hàng cuối của itemset cuối, và
  một nút được ghi nhận TRƯỚC khi mở rộng con nên mọi tổ tiên của nút còn
  sống đều còn sống); `|Occ(Y)|` là đại lượng MỚI, cần một lượt quét riêng vì
  hậu tố nói chung không phải nút của cây.
- `IrhuspRuleIncremental` — duy trì tập luật khi CSDL tăng trưởng. `|Occ(t)|`,
  `u(t)`, `|Occ(X)|` đọc từ cây đã được bản khai thác gia tăng cập nhật; chỉ `|Occ(Y)|`
  phải tự duy trì, và CHỈ quét các chuỗi được nối dài. Công thức cộng dồn
  đếm **xuất hiện THỰC SỰ MỚI** (`Y` có trong bản mới của chuỗi và KHÔNG có
  trong bản cũ của chính chuỗi đó), không phải mọi chuỗi LDB có chứa `Y` —
  một chuỗi có thể vừa được nối dài vừa đã chứa `Y` từ trước, và cộng ẩu sẽ
  đếm nó hai lần.
- `RuleThresholds`/`RuleFilter`/`RuleReport` — lọc theo sáu ngưỡng, xếp hạng
  utility giảm dần, hoà thì Kulczynski giảm dần, hoà tiếp thì theo một thứ tự
  mẫu cố định để danh sách hiển thị TÁI LẬP được giữa các lần chạy.
- `RuleWorkCounters` — bộ đếm bất biến theo máy (số lượt tra cây, số lượt quét
  đầy đủ, số chuỗi LDB đã chứa sẵn hậu tố…). Bộ đếm cuối là thứ làm cho phép
  kiểm đếm-trùng KHÔNG rỗng: nó nói ca nguy hiểm có thật sự xảy ra hay không.

Kiểm chứng (54 phép kiểm toàn kho, tất cả xanh — hiện vật
`results-invariant/rule-gate2-test-suite/`):

- `RuleMeasuresGroundTruthTest` — DỰNG một CSDL bán lẻ 5 khách hàng sao cho
  các đại lượng khai thác ra đúng ví dụ số đã tính tay, rồi đối chiếu cả bảy
  độ đo: support 0,6 · confidence 1,0 · utility 340 · lift 1,25 · conviction ∞
  · all-confidence 0,75 · Kulczynski 0,875. All-confidence kiểm hai cách
  (dạng `min` và dạng rút gọn `|Occ(t)|/max(|Occ(X)|,|Occ(Y)|)`).
- `IrhuspRuleIncrementalDifferentialTest` — tiêu chí đúng đắn chính tắc: cập
  nhật gia tăng phải khớp TUYỆT ĐỐI (so sánh dấu phẩy động CHÍNH XÁC, không
  dung sai) với sinh lại từ đầu trên `SD'`. Kịch bản: nối dài chuỗi có sẵn ·
  khách hàng hoàn toàn mới · mặt hàng lần đầu xuất hiện · NHIỀU vòng liên
  tiếp (mỗi vòng dùng kết quả vòng gia tăng trước) · quét ngẫu nhiên · và
  kịch bản chuyên biệt cho chuỗi VỪA được nối dài VỪA đã chứa hậu tố từ
  trước. Mỗi kịch bản trả về SỐ LUẬT đã so và khẳng định số ấy > 0 (so 0 cặp
  là chưa kiểm, không phải đã đạt).
- `RuleModelInvariantTest` — tính lại `|Occ(·)|` từ định nghĩa rồi so; kiểm
  bao hàm trên từng chuỗi; kiểm phép tách dựng lại đúng mẫu nguồn; và ép chạy
  NHÁNH DỰ PHÒNG quét đầy đủ cho `|Occ(X)|` bằng cách đưa vào một cây đã bị
  tước tổ tiên, rồi khẳng định nhánh ấy cho cùng con số.
- `RuleFilterTest` — ngưỡng, thứ tự hiển thị, và cách in conviction ở hai ca
  không phải số hữu hạn.

**Phép kiểm đã được chứng minh là BÁC BỎ ĐƯỢC**, không chỉ được tin là vậy:
`tools/verify_rule_tests_reject_faults.py` tiêm 5 lỗi vào chính mã sản xuất,
xác nhận từng phép tiêm ĐÃ VÀO ĐÚNG CHỖ (đếm số khớp trước khi ghi, khôi phục
và so mã băm sau khi chạy), và đòi bộ kiểm phải đỏ ở cả 5. Hiện vật:
`results-invariant/rule-fault-injection/`.

- Vòng chạy ĐẦU (`20260902T212036`) bắt được **4/5** — phép tiêm lệch vị trí
  tách KHÔNG bị bắt. Nguyên nhân đo được: **đối chiếu vi sai về nguyên tắc
  không thể bắt lỗi nằm trên ĐƯỜNG ĐI CHUNG của hai phía** (cả bản gia tăng
  lẫn bản sinh lại đều gọi cùng hàm tách, nên một phép tách sai thì sai giống
  hệt nhau ở cả hai và phép so vẫn khớp). Đã bổ sung
  `everyRuleSplitsItsSourcePatternExactlyAtTheSplitPoint` kiểm theo ĐỊNH
  NGHĨA (ghép lại `X` rồi `Y` phải ra đúng mẫu nguồn), kèm bộ đếm bắt buộc có
  luật với `p ≥ 2` — vì với mẫu 2 itemset thì mọi phép lệch vị trí tách đều
  VÔ HIỆU, ca kiểm sẽ rỗng mà vẫn báo đạt.
- Vòng chạy SAU (`20260902T212226`) bắt **5/5**.

Còn mở của tầng luật: đánh giá hit-rate@k so với RuleGrowth/ERMiner và
benchmark hiệu năng hoãn đến pha THỰC NGHIỆM, khi đã có dữ liệu thực và máy
đo được khai báo trong RUNBOOK.md.
