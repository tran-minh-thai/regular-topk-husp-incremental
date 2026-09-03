<!-- historical-record: mọi trích dẫn dưới đây là bản ghi lại thứ ĐÃ BỊ GỠ ở nơi khác, không phải một trích dẫn đang có hiệu lực. Bộ kiểm tham chiếu chéo bỏ qua tệp mang dấu này — sửa nhật ký để chiều bộ kiểm là làm hỏng chính thứ nhật ký dùng để làm. -->

# NHẬT KÝ KHO MÃ — chỉ thêm, không sửa mục cũ

Tệp này là **nhật ký**: ghi theo thời gian, **không bao giờ sửa một mục đã ghi**.
Trạng thái hiện tại của kho mã nằm ở `README.md` (**hiện trạng**, viết đè, luôn
ngắn). Khi hai tệp lệch nhau thì **nhật ký thắng** và `README.md` phải được viết
lại từ nhật ký.

Mỗi mục có bốn phần, thiếu phần nào thì mục ấy vô dụng về sau:
**TRƯỚC** (trạng thái cũ, nguyên văn, kể cả khi nó sai) · **ĐO GÌ** (lệnh, tham
số, hiện vật) · **SAU** (trạng thái mới) · **HẾT HIỆU LỰC** (con số nào, tài
liệu nào đang trích nó).

---

## 2026-09-02 — CỔNG 2 của IRHUSP-Rule: cài đặt gói `irhusprule/` và kiểm chứng

**TRƯỚC.** `README.md` ghi: *"IRHUSP-Rule (Nhóm nội dung 2) — CỔNG 1 (mô hình
hình thức + chứng minh) đã xong trong baibao.tex mục `sec:rule`, CHƯA có dòng
code nào"* và *"Bước tiếp theo (CỔNG 2, chưa bắt đầu): cài đặt Java
`IrhuspRuleMiner`/`IrhuspRuleIncremental`…"*. Kho mã có 19 tệp nguồn + 7 tệp
kiểm thử, 37 phép kiểm, tất cả thuộc tiền xử lý và IRHUSP-Miner.

**ĐO GÌ.**

| việc | lệnh | hiện vật |
|---|---|---|
| bộ kiểm toàn kho | `python3 tools/run_and_record.py --into results-invariant/rule-gate2-test-suite -- mvn -o test` | `results-invariant/rule-gate2-test-suite/20260902T212405/` |
| tiêm lỗi để chứng minh bộ kiểm bác bỏ được | `python3 tools/verify_rule_tests_reject_faults.py` | `results-invariant/rule-fault-injection/20260902T212036/` và `.../20260902T212226/` |
| mã tiếng Anh, không số hiệu bản thảo | `python3 tools/run_and_record.py --into results-invariant/rule-gate2-language-check -- python3 tools/check_source_language.py --path src --quiet` | `results-invariant/rule-gate2-language-check/20260902T212414/` |

Môi trường ghi trong `run_meta.json` của từng lượt: macOS arm64, OpenJDK 26.0.1,
Maven 3.9.16, commit `6b50cbf` với `tree = MODIFIED` (mã của cổng này **chưa
commit** tại thời điểm chạy — xem mục HẾT HIỆU LỰC).

**SAU.**

- 9 lớp mã nguồn mới trong `src/main/java/irhusprule/` và 4 lớp kiểm thử trong
  `src/test/java/irhusprule/`. Chi tiết từng lớp: `README.md`, mục "Trạng thái".
- Bộ kiểm toàn kho: **54 phép kiểm, 0 thất bại** (trước: 37).
- Tiêm lỗi: **5/5 bị bắt** ở vòng chạy thứ hai.
- Kiểm ngôn ngữ: gói `irhusprule/` (9 + 4 tệp) **0 phát hiện**.

**Ba điều đo được, không phải suy ra:**

1. **Đối chiếu vi sai KHÔNG bắt được lỗi trên đường đi chung của hai phía.**
   Vòng tiêm lỗi ĐẦU bắt 4/5: phép tiêm lệch vị trí tách lọt qua, vì cả bản gia
   tăng lẫn bản sinh lại từ đầu đều gọi cùng một hàm tách, nên phép tách sai thì
   sai giống hệt nhau ở hai phía và phép so vẫn khớp. Đã bổ sung một phép kiểm
   theo **định nghĩa** (`everyRuleSplitsItsSourcePatternExactlyAtTheSplitPoint`:
   ghép `X` rồi `Y` phải dựng lại đúng mẫu nguồn); vòng SAU bắt 5/5.
2. **Ca kiểm của phép tách chỉ tồn tại khi mẫu nguồn có ≥ 3 itemset.** Với mẫu
   2 itemset, `p` chỉ có một giá trị hợp lệ nên mọi phép lệch vị trí tách đều
   **vô hiệu**. Đo trên lưới kịch bản `basicGrowth` (k=1..5 × maxReg=2..6):
   **30 luật, 0 luật có `p ≥ 2`**, mẫu nguồn dài nhất chỉ 2 itemset. Trên CSDL
   ngẫu nhiên (k=4, maxReg=6): **101 luật, 32 luật có `p ≥ 2`**. Phép kiểm mới
   vì vậy chạy trên CSDL ngẫu nhiên và **khẳng định số luật có `p ≥ 2` > 0**.
3. **Nhánh dự phòng quét đầy đủ cho `|Occ(X)|` không bao giờ chạy trong luồng
   bình thường**, vì mẫu tiền tố luôn là nút tổ tiên còn sống trong cây ứng
   viên. Đã ép nhánh ấy chạy bằng cách đưa vào một `MiningResult` có cây bị
   tước tổ tiên, và khẳng định nó cho **cùng con số** — thay vì để một nhánh
   không ai chạy nằm trong mã.

**HẾT HIỆU LỰC.**

- Câu *"CHƯA có dòng code nào"* và *"CỔNG 2, chưa bắt đầu"* trong `README.md`
  đã bị thay. Cùng nội dung ấy **vẫn còn** trong `paper/baibao.tex`, khối
  `\todo` cuối mục `sec:rule` (*"CÒN MỞ: CỔNG 2 … CHƯA bắt đầu"*) — tệp bản
  thảo do phía nội dung ghi, **chưa sửa từ phía mã**.
- Không con số thực nghiệm nào bị thay: cổng này **không sinh ra số hiệu năng
  nào**. Mọi con số ở trên là **bộ đếm** (số phép kiểm, số luật, số phép tiêm
  bị bắt) — bất biến theo máy, nên nằm ở `results-invariant/`.
- `src/` và `pom.xml` **vẫn chưa được theo dõi bởi git** (tình trạng có từ
  trước cổng này). Mọi `run_meta.json` của lượt chạy hôm nay vì vậy ghi
  `git_tree: MODIFIED` và commit `6b50cbf` — commit ấy **không mô tả mã đã
  chạy**. Đây là khoản nợ phải trả trước khi bất kỳ số nào của kho này được
  trích vào bản thảo.
- Nợ kỹ thuật đã đo, chưa xử: `tools/check_source_language.py --path src` báo
  **95 phát hiện trong 15 tệp** — toàn bộ thuộc mã CŨ (`preprocessing/`,
  `irhuspminer/`), đều là **số hiệu mục/định lý của bản thảo** trong chú thích
  (`baibao.tex muc 3.6`, `Thuat toan 1`, `Dinh nghia 18`, `eq:reg-lazy`…), cộng
  chú thích viết bằng tiếng Việt không dấu mà bộ kiểm không bắt được. Chúng sẽ
  **chết** ngay khi bản thảo đánh số lại.

---

## 2026-09-03 — Dọn nợ ngôn ngữ: toàn bộ mã nguồn sang tiếng Anh, bỏ số hiệu bản thảo

**TRƯỚC.** `tools/check_source_language.py --path src` báo **95 phát hiện trong
15 tệp**, toàn bộ thuộc mã cũ (`preprocessing/`, `irhuspminer/`): chú thích viết
bằng tiếng Việt không dấu, và số hiệu mục/định lý của bản thảo nằm trong chú
thích (`baibao.tex muc 3.6`, `Thuat toan 1`, `Dinh nghia 18`, `eq:reg-lazy`,
`thm:pruning`…). Thông báo lỗi cũng bằng tiếng Việt (`"k phai duong"`,
`"Khach hang ... bi RUT NGAN"`…). Gói `irhusprule/` mới thì đã sạch.

**ĐO GÌ.** Chia làm hai lượt, mỗi lượt có phép kiểm riêng.

*Lượt A — chỉ chú thích.* Biên dịch **không kèm thông tin gỡ lỗi**
(`javac -g:none --release 11`) trước và sau, rồi so **mã băm sha256 của từng
tệp `.class`**. Bỏ thông tin gỡ lỗi làm số dòng và tên biến cục bộ biến mất
khỏi mã byte, nên chú thích và cách xuống dòng không thể ảnh hưởng kết quả —
mọi khác biệt còn lại đều là khác biệt thật.

> **28/28 lớp TRÙNG KHÍT.** Sửa chú thích không đụng một byte hành vi nào.

*Lượt B — thông báo lỗi.* Dịch 14 tệp có chuỗi tiếng Việt, biên dịch lại và so
tiếp: **đúng 14 lớp đổi mã byte**, bằng đúng số tệp đã sửa chuỗi. Đây cũng là
bằng chứng phép so ở lượt A **không rỗng** — nó có bắt được thay đổi thật.

*Kiểm bộ kiểm.* Tiêm một dòng `// Định lý 17 mục 3.8 baibao.tex` vào một tệp
sạch: bộ kiểm báo **2 phát hiện** (dấu thanh tiếng Việt + số hiệu bản thảo) và
**thoát mã 1**; khôi phục thì thoát mã 0.

**SAU.**

- `tools/check_source_language.py --path src`: **39 tệp, 0 phát hiện**.
- Bộ kiểm toàn kho: **54 phép kiểm, 0 thất bại** (không đổi).
- Tiêm lỗi luật: **5/5 bị bắt**, hiện vật
  `results-invariant/rule-fault-injection/20260903T071330/`.
- Một ngoại lệ có chủ ý: tên phương thức trong
  `SequenceUtilityGroundTruthTest` vẫn mang **số hiệu định nghĩa của CÔNG
  TRÌNH ĐƯỢC TRÍCH DẪN** (`definition13_...`). Số hiệu ấy đã công bố nên **cố
  định**, khác hẳn số hiệu của bản thảo đang viết — thứ sẽ chết khi bản thảo
  đánh số lại. Ranh giới này ghi ngay trong Javadoc của lớp đó.

**HẾT HIỆU LỰC.**

- Dòng *"95 phát hiện trong 15 tệp"* trong mục nhật ký ngày 2026-09-02 và mục
  tương ứng ở `README.md` **hết hiệu lực**: con số hiện tại là 0.
- Không con số kết quả nào bị ảnh hưởng: mã byte của phần tính toán không đổi
  ở lượt A, và lượt B chỉ đổi chuỗi thông báo lỗi.
- **Còn nợ:** hai commit sẵn có mang thông điệp **tiếng Việt** và một trong hai
  trích số hiệu đề cương (*"theo Mục 9 đề cương"*). Chúng vi phạm cùng nguyên
  tắc vừa dọn, nhưng sửa chúng phải viết lại lịch sử git nên **chưa làm** —
  chờ quyết định.

---

## 2026-09-03 — Viết lại toàn bộ lịch sử git: danh tính thật, thông điệp tiếng Anh

**TRƯỚC.** Bốn commit, hai vấn đề nằm ở hai commit gốc:

- tác giả và người commit là **danh tính giả** `IRHUSP Researcher
  <researcher@example.com>` — một địa chỉ không tồn tại nằm trong kho sẽ công bố;
- thông điệp viết **tiếng Việt**, và một trong hai trích số hiệu tài liệu nội bộ
  (*"theo Mục 9 đề cương"*) — đúng thứ nguyên tắc mã-tiếng-Anh cấm, vì số hiệu ấy
  **chết** ngay khi đề cương đánh số lại.

**ĐO GÌ.**

- Viết lại bằng `git filter-branch` với hai bộ lọc: một đổi danh tính **chỉ ở
  commit mang địa chỉ giả** (giữ nguyên hai commit đã đúng), một thay thông điệp
  theo dòng tiêu đề. Ngày tháng gốc giữ nguyên.
- **Phép kiểm cốt lõi:** so **mã băm cây tệp của cả bốn commit** trước và sau.
  Thông điệp và danh tính nằm ngoài cây, nên cây phải trùng khít; lệch một cái là
  đã đụng nội dung.
- Quét lại toàn bộ tham chiếu tìm địa chỉ giả và tìm số hiệu tài liệu nội bộ.

**SAU.**

- **4/4 cây tệp TRÙNG KHÍT** — không một byte nội dung nào đổi.
- 0 lần xuất hiện của địa chỉ giả; 0 số hiệu đề cương/cẩm nang trong thông điệp.
- Bộ kiểm: **54 phép kiểm, 0 thất bại**, chạy từ cây sạch, hiện vật
  `results-invariant/rule-gate2-test-suite/20260903T102218/` ghi
  `git_commit: f43daf7…`, `git_tree: clean`.

**Một bẫy đã gặp trong chính lượt này.** Sau khi `filter-branch` chạy xong, phép
quét vẫn báo **2 lần** xuất hiện địa chỉ giả. Không phải bộ lọc hỏng: `filter-branch`
để lại tham chiếu sao lưu `refs/original/...` trỏ vào bản CŨ, và `git log --all`
đọc cả chúng. Phải xoá `refs/original`, xoá nhật ký tham chiếu, rồi dọn rác thì mới
sạch. Bài học chung: **quét theo tham chiếu thì phải biết mình đang quét những tham
chiếu nào** — con số 2 ấy đúng, chỉ là nó nói về thứ khác với thứ đang hỏi.

**HẾT HIỆU LỰC — và đây là phần đắt nhất.**

Viết lại lịch sử làm **mọi mã băm commit đổi**, nên mọi hiện vật đã ghi mã băm cũ
nay **trỏ vào commit không còn tồn tại**. Đo được **2 mã băm chết** trong
`results-invariant/`:

| mã băm ghi trong hiện vật | hiện vật | trạng thái |
|---|---|---|
| `120c57cfe262…` | `rule-gate2-test-suite/20260903T071543/` | **CHẾT** — commit đã bị viết lại |
| `6b50cbfbc1be…` | ba hiện vật ngày 2026-09-02 | **CHẾT** — commit đã bị viết lại |

Ba hiện vật ngày 02-09 vốn đã khai `git_tree: MODIFIED`, tức mã băm ấy **chưa bao
giờ** mô tả mã đã chạy; nay nó còn không tồn tại. **Không sửa các tệp ấy** — chúng
là hiện vật, ghi lại đúng những gì đã xảy ra. Ghi ở đây rằng chúng **không tra ngược
được**, thay vì gắn cho chúng một mã băm đoán.

Lượt chạy **có hiệu lực** để trích số là `20260903T102218` (mã băm sống, cây sạch).

**Nhận ra được vì đã đo.** Câu hỏi *"còn hiện vật nào trỏ vào commit không còn nữa"*
cơ giới hoá được: trích mọi `git_commit` trong `results-invariant/`, rồi kiểm từng
cái bằng `git cat-file -e`. Không chạy phép kiểm ấy thì hai mã băm chết nằm im
trong kho và người đọc sau tưởng chúng tra được.

---

## 2026-09-03 — Tài liệu trong kho không còn trích tài liệu NGOÀI kho

**TRƯỚC.** Bộ kiểm chỉ quét tệp `.java`, nên nợ vừa dọn trong mã vẫn nguyên
trong tài liệu. Đo được **16 chỗ** trích sổ tay/đề cương nội bộ và khoảng **25
chỗ** trích số hiệu bản thảo, nằm ở `README.md`, `RUNBOOK.md`,
`datasets/README.md` — ví dụ *"mục 4.2.3 cẩm nang"*, *"đề cương Mục 9"*,
*"Nhóm nội dung 2"*, *"baibao.tex mục 3.6"*, *"Định lý thm:pruning"*,
*"eq:reg-lazy"*, *"Thuật toán 1/2/3/4"*.

Hai thứ này hỏng theo hai kiểu khác nhau, và **cả hai đều hỏng lặng lẽ**:

- trích **sổ tay/đề cương**: hai tài liệu ấy **không nằm trong kho và sẽ không
  bao giờ nằm trong kho**, nên với người đọc kho thì câu trích ấy không chỉ vào
  đâu cả;
- trích **số hiệu bản thảo**: chết ngay khi bản thảo đánh số lại, mà không có
  gì báo — câu văn vẫn đọc trôi, chỉ là nó trỏ sai chỗ.

**ĐO GÌ.** Thay từng chỗ trích bằng **chính nguyên tắc, phát biểu bằng lời**,
chứ không bằng một số hiệu. Ví dụ *"số liệu thời gian phụ thuộc máy theo mục
2.2.5 của cẩm nang"* thành một đoạn nói rõ hai lớp số (phụ thuộc máy và không
phụ thuộc máy) khác nhau ở đâu và vì sao phải tách ngay từ lúc ghi. Cách này
làm tài liệu **dài hơn nhưng tự đứng được**, và không có gì để chết.

Rồi mở rộng `tools/check_source_language.py` sang `.md`, với **luật riêng cho
mỗi loại tệp**: tệp mã phải tiếng Anh; tài liệu được viết tiếng Việt, nhưng cả
hai đều không được trích ra ngoài kho.

**SAU.**

- `python3 tools/check_source_language.py --path .` → **39 tệp mã + 3 tài liệu,
  0 phát hiện**. Hiện vật: `results-invariant/doc-cross-reference-cleanup/20260903T102914/`.
- Bộ kiểm: **54 phép kiểm, 0 thất bại** — sửa tài liệu không đụng mã.
- Tiêm lỗi để chứng minh bộ kiểm mở rộng **bác bỏ được**, 4 ca, bắt **4/4**:
  trích sổ tay nội bộ vào tài liệu · trích nhãn bản thảo vào tài liệu · trích
  số hiệu bản thảo vào tệp mã · **gỡ dấu historical-record khỏi nhật ký**.

**Một quyết định thiết kế đáng ghi: nhật ký này TỰ KHAI, không bị liệt tên.**

Nhật ký chứa đầy trích dẫn của chính những chuỗi vừa bị cấm — vì công việc của
nó là **ghi lại cái đã bị gỡ**. Một phép đếm không tách "câu **dùng** một trích
dẫn" khỏi "câu **nói về** một trích dẫn" sẽ báo nhật ký là vi phạm, và sức ép
sẽ đẩy người ta đi sửa nhật ký cho vừa lòng bộ kiểm — tức phá đúng thứ nhật ký
tồn tại để làm.

Cách xử: nhật ký mang dấu `historical-record` ở đầu tệp, và bộ kiểm bỏ qua
**tệp nào tự mang dấu ấy**. Đây là **thuộc tính tệp tự khai**, KHÔNG phải danh
sách tên tệp loại trừ — danh sách tên sẽ lạc hậu ngay lần thêm tệp nhật ký thứ
hai. Ca tiêm lỗi thứ tư kiểm đúng điều này: gỡ dấu đi thì bộ kiểm bắt ngay, tức
phép bỏ qua ấy **có thật sự đang bỏ qua thứ gì đó**, không phải một nhánh chết.

**HẾT HIỆU LỰC.** Không con số kết quả nào bị ảnh hưởng. Câu *"bộ kiểm hiện chỉ
quét tệp `.java`"* ở các mục nhật ký trước **hết hiệu lực**: nay quét cả `.md`.
