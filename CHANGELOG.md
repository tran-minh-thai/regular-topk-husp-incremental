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
