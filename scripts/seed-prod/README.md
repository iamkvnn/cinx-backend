# Prod seed

## Bổ sung 14 khóa thực hành

Danh mục có 23 khóa, 3 giảng viên và 10 học viên mẫu. Chạy từ thư mục gốc backend với Python 3.10 trở lên.
Các lệnh sau chỉ kiểm tra cục bộ.

```bash
python scripts/seed-prod/seed_prod.py --dry-run --with-lab
python scripts/seed-prod/workshops.py
python scripts/seed-prod/seed_policies.py --dry-run
python -m unittest discover -s scripts/seed-prod
mvn -pl learning -am "-Dtest=LabTemplatesTest,LabPackageCodecTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

### Nạp bổ sung vào môi trường đã có seed

1. Giữ lại `.cache/accounts.local.csv` của đúng môi trường. Chạy `python scripts/seed-prod/accounts_sql.py`
   rồi nhập các tệp `.cache/accounts.<db>.sql` vào đúng DB, bắt đầu bằng authdb. INSERT IGNORE giữ mật khẩu
   cũ trong DB. Nếu thiếu CSV cũ, cần khôi phục trước khi chạy để đăng nhập các tài khoản đã có.
2. Đặt SEED_BASE_URL và SEED_ADMIN_EMAIL. Dùng voucher 100% còn hiệu lực cho 48 đơn, tối đa 6 đơn mới
   mỗi người. SEED_WORKSHOP_VOUCHER mặc định là CINX-HOC-THU. Luồng này không tự phát voucher.
3. Chạy lần lượt hai lệnh dưới đây. Nếu đã có khóa cùng tên ở dạng nháp, kiểm tra bằng tài khoản giảng viên.
   Đảm bảo lab runner hoạt động và có hai video python-cai-dat.mp4, python-bien-kieu.mp4 trong .cache/media.
   Đợi duyệt khóa và đồng bộ sang commerce trước khi chạy lệnh thứ hai. Nếu đã xuất bản bản chỉ có bài đọc,
   thêm quiz cuối khóa theo YAML và duyệt lại. Script kiểm tra tên và loại bài trước khi tạo đơn.

```bash
python scripts/seed-prod/seed_prod.py --only charts git-team research ux-writing travel-english python-sales java-stock js-data react-state spring-books postgres dsa-window fullstack-library node-ops --with-lab --no-enrol
python scripts/seed-prod/workshops.py --apply --feature-reviews
```

Mỗi tài khoản hoàn thành 3 bài đọc và quiz ở một khóa rồi học 1 hoặc 2 bài ở khóa khác. Mỗi khóa trong 5 khóa ngắn nhận 2 câu hỏi,
2 đánh giá có nhãn mẫu và 2 yêu cầu chứng chỉ. Giảng viên trả lời và duyệt cho người thứ nhất.
Người thứ hai còn trong hộp việc. Khi chạy lại, tác vụ giữ nguyên phản hồi đã có và không mở lại việc đã xử lý.
8 khóa được thêm vào danh sách nổi bật. Bỏ `--feature-reviews` để bỏ qua bước đưa 5 đánh giá lên trang nổi bật.
Đánh giá mẫu vẫn tính vào điểm trung bình của khóa. 12 câu đố được thêm vào kho luân phiên theo ngày.

4. Kiểm tra và nhập `.cache/workshops-YYYY-MM-DD.learningdb.sql` vào learningdb trong ngày tạo theo giờ Việt Nam.
   Tệp mô phỏng 30 ngày hoạt động, có thể trước thời điểm đơn mẫu được tạo. Tệp đặt lại chuỗi hiện tại
   của 10 tài khoản mẫu, giữ kỷ lục cao hơn và các hoạt động đã có. Dữ liệu SQL không phát sự kiện học tập.
5. Chạy `python scripts/seed-prod/seed_policies.py --only certificate --draft-only` để tạo bản nháp chính sách
   chứng chỉ. Duyệt nội dung trong admin trước khi công bố. Bỏ `--only certificate` nếu cần tạo đủ 6 bản nháp.

### Các khóa lập trình

| Khóa | Lab có kiểm thử |
|---|---|
| java-stock | Java 21, đối soát tồn kho và xử lý phiếu sai |
| js-data | Node.js, đếm từ và tổng hợp giỏ hàng |
| react-state | React 19, bộ đếm với Vitest |
| spring-books | Spring Boot, phân trang bằng MockMvc |
| postgres | Truy vấn SQL với pytest và phục hồi PostgreSQL 16 trong máy lab |
| dsa-window | Java 21, tìm đoạn liên tiếp không trùng |
| fullstack-library | API Spring Books và giao diện React BookPage, ghép ứng dụng trong bài cuối |
| node-ops | Hai máy Linux riêng cho sửa ứng dụng Node và cấu hình Nginx |

Để chỉ tạo 8 khóa này, dùng lệnh seed_prod.py ở trên với danh sách từ java-stock tới node-ops.
workshops.py cần đủ 14 khóa bổ sung đã duyệt. Mỗi học viên học thêm 2–3 khóa lập trình. Script
giữ các bài lab cho người học tự thực hành. Các gói trong labs/ được gửi qua API tạo và lưu bản nháp.
Lab môi trường dùng máy STANDARD. Mỗi bản phát hành cần đúng hash đã qua kiểm tra. SEED_LAB_WAIT
quy định thời gian chờ từng bài, mặc định 600 giây. Nếu lỗi, kiểm tra log runner và chạy lại sau khi sửa.

### Chuỗi học và bộ lọc 30 ngày

| Học viên | Chuỗi ngày | Học viên | Chuỗi ngày |
|---|---:|---|---:|
| yen-ly | 1 | lan-pham | 14 |
| mai-dang | 3 | duc-le | 29 |
| khang-ho | 6 | linh-do | 30 |
| bao-tran | 7 | thao-nguyen | 45 |
| nam-bui | 99 | hung-vo | 100 |

Các chuỗi dài hơn 30 ngày có phần tích lũy trước kỳ ở user_streak. Chỉ tạo nhật ký trong 30 ngày gần nhất.
Các mốc 3, 7, 30, 100 mở trang phục theo kỷ lục. Thông báo mốc 7, 30, 100 còn phụ thuộc mốc đã xem.
Chạy lại cùng ngày giữ hoạt động đã có. Trên tài khoản từng dùng, dữ liệu thật có thể khác lịch mô phỏng.

**Chỉ dành cho bản demo tách biệt.** Thêm `--demo-dates` vào lệnh workshops.py khi muốn sinh 3 tệp
`.cache/demo-dates-YYYY-MM-DD.<db>.sql`. Sau khi các hàng đợi xử lý xong, đối soát 48 đơn và quyền học,
rồi nhập từng tệp vào đúng DB commerce, learning và reporting của bản demo. Tệp thay đổi ngày đặt, sử dụng
voucher, thanh toán, cấp quyền và ngày báo cáo của các đơn mẫu để phân bố trên 30 ngày. Không nhập các tệp
này vào hệ thống giao dịch thật. Ngày mô phỏng có thể sớm hơn ngày xuất bản hoặc thời hạn voucher thực tế.
Doanh thu vẫn bằng 0 đồng. Script không sửa số tiền, không tạo sự kiện phân tích hành vi giả.

### Hoạt động và hộp việc

- Python bán hàng dùng lại hai video nhập môn, lab tổng và số lớn nhất, cùng bài đọc, quiz và đề mới.
  Hưng đạt 9/10, Bảo đạt 3/10 với nhận xét yêu cầu làm lại, Linh chờ chấm. Backend chỉ cho nộp một lần,
  học viên không thể xóa bài đã chấm. Không giả lập trạng thái nộp lại. Video và lab vẫn để học viên thực hành.
- Mỗi học viên có lịch 20–60 phút mỗi buổi, mục tiêu ngày và ghi chú riêng. Giữ lịch và mục tiêu cũ nếu có.
  Với tài khoản mới, vòng kết bạn tạo 10 cặp bạn và 10 lời mời đang chờ. Quan hệ đã có được giữ lại.
- Không chạy thêm phase instructor của seed_activity.py trên cùng khóa vì phase đó có thể trả lời các mục đang chờ.
- Để diễn tập bảng xếp hạng trực tiếp, cài dependencies của campus, đặt SEED_CAMPUS_WS trỏ tới endpoint
  Campus tin cậy của cùng môi trường. Chạy `python scripts/seed-prod/live_quiz.py` để kiểm tra SDK.
  Thêm `--apply` để mở một trận 3 câu ở khu của minh-tuan với 3 học viên Python. Chạy khi phòng trống.
  Trận tốn một lượt quiz, có phát sự kiện hoạt động. Hạng chỉ hiện trong trận và phần tổng kết của người chơi.

### Đối soát sau khi nạp

Chờ hàng đợi xử lý và nhập tệp chuỗi học. Chạy riêng từng tệp `.cache/check-*.sql` do workshops.py sinh ra.
Mỗi truy vấn trả về các dòng thiếu hoặc lệch. Kết quả mong đợi ngay sau seed là 0 dòng ở mỗi truy vấn.

| Tệp | Kiểm tra |
|---|---|
| check-commercedb.sql | 48 đơn PAID, đúng học viên, khóa, giá và giảm giá 100% |
| check-learningdb.sql | Quyền học, tiến độ, lịch, ghi chú, mục tiêu, chuỗi, hộp việc, bản phát hành lab và điểm bài nộp |
| check-userdb.sql | Cặp bạn và lời mời |
| check-reportingdb.sql | order_projection theo từng ID đơn và số tiền. Doanh thu ròng bằng 0 |
| check-recommendation.sql | MySQL, khóa PUBLISHED, vector không rỗng, đủ chương và ID bài |
| check-assistant.sql | PostgreSQL, transcript có vector cho từng video sau khi tạo phụ đề |

Nếu reporting thiếu đơn, kiểm tra commerce_outbox và reporting.commerce.queue. Nếu thiếu vector, kiểm tra
dịch vụ embedding trước khi cân nhắc POST /api/v1/admin/courses/recommendation/replay. API này phát lại
toàn bộ danh mục công khai. Script không tự gọi. Với assistant, kiểm tra subtitle-ai và transcript_reindex.
Các kiểm tra áp dụng cho đợt bổ sung, không chứng minh chất lượng xếp hạng tìm kiếm hay nội dung phản hồi AI.

Lộ trình nổi bật lưu rõ từng bài học cùng thứ tự và phase do admin sắp xếp. Khi dùng mẫu, web tạo lộ trình học viên
từ đúng danh sách bài đó, không bung toàn bộ bài ngoài ý muốn. Để tạo hoặc cập nhật hai lộ trình lập trình mẫu, chạy
`python scripts/seed-prod/featured_paths.py --base-url http://localhost:8080`; script kiểm tra curriculum đã xuất bản,
đăng nhập admin có MFA và chỉ ghi các lộ trình seed cùng tên. `--dry-run` kiểm tra cấu hình mà không gọi API.

## Base seed

| Part | What | How it gets in |
|---|---|---|
| Accounts | 3 instructors, 10 learners, each with a random password | `accounts_sql.py` writes SQL; you run it on the server (registering through the API needs the mailed code) |
| Categories, courses | 23 courses with --with-lab, PDF articles, quizzes, assignments with sample files, a cover each | `seed_prod.py`, API |
| Approval | each course is submitted by its instructor, approved by your admin | `seed_prod.py`, API |
| Enrollments | sample learners hold a few courses through voucher `CINX-HOC-THU` (100%, 30 days) | `seed_prod.py`, API; orders show 0 đ |

Video lessons use two narrated sample videos built by `make_media.py` (slides drawn with Pillow, Vietnamese speech from
the VieNeu server on the worker over ssh, joined with ffmpeg; set `SEED_TTS_HOST` and `SEED_SSH_KEY`). They land in
`.cache/media/` and the loader uploads them. Creating a video lesson makes the learning service request AI subtitles, so
on production the subtitle-ai worker transcribes each one. A lab lesson (`type: lab`, a shipped template) is added only
with `--with-lab`, because its check needs the lab runner that the learning service reaches on production.

On a throwaway local stack, `SEED_TOTP_SECRET` makes the loader compute the admin's code, and `SEED_UPLOAD_CONNECT_TO`
(for example `localhost:9000`) reaches an object store whose signed host exists only inside docker.

## Run

Python 3.10+ with `pip install argon2-cffi pyyaml fpdf2 pillow requests`. A TTF with Vietnamese support is needed
(Arial on Windows and macOS, DejaVu on Linux; `SEED_FONT_DIR` points elsewhere).

```bash
python scripts/seed-prod/seed_prod.py --dry-run            # checks content, renders every PDF and cover, calls nothing
python scripts/seed-prod/accounts_sql.py                   # SQL in .cache/, passwords in .cache/accounts.local.csv
```

1. Run the `.cache/accounts.<db>.sql` files in their databases on the server (`authdb` first). They use `INSERT IGNORE`,
   so a second run changes nothing.
2. Load the courses, with an admin who has TOTP set up:

```bash
SEED_ADMIN_EMAIL=... python scripts/seed-prod/seed_prod.py --base-url https://api.example.com
```

It asks for the admin password and the current TOTP code (twice: before and after the instructors' work). `--only html-css`
loads one course; `--no-enrol` skips the learners. A course whose title already exists is left alone.

## Verified locally (2026-12-17)

Run against a local stack (auth, user, learning, commerce, gateway): 8 courses built, submitted and approved; 68 lessons
(40 article PDFs, 20 quizzes, 8 assignments with 22 attachments); 13 voucher orders paid and 13 enrollments. Things the
API taught us, already handled in the loader:

- Creating a category answers without its id; the loader reads the list again.
- The upload URL is signed with `x-amz-acl: public-read`, so the PUT must send that header.
- `assignment_lesson.description` holds 255 characters; the full brief is an attached PDF.
- Creating an assignment with attachments returns 500 (the attachments are saved before the assignment row exists), so
  the loader creates it empty and adds the files with PUT. That is a backend bug worth fixing.
- A PERCENT voucher needs `maxDiscountAmount`.
- Commerce learns of an approved course through an event, so the first cart call may say "unavailable"; the loader retries.
- The gateway rate-limits sign-ins (429 after a handful), so tokens are reused for 10 minutes.

Not verified: the account SQL for `notificationdb` and `reportingdb` (those services were not running, so the tables did
not exist), cover images displaying, and any run against prod.

## Files

`content/*.yaml` one course each, `content/people.yaml` the accounts, `assets.py` PDFs, covers and the assignments'
sample data, `CLEANUP.md` how to remove the old demo seed from prod.

## Plans

`plans.yaml` holds the paid plan catalog; no API writes a plan price, so it goes in by SQL. `plans_stripe.py` prints a script that
creates the Stripe test-mode products and prices (run it where the commerce env file is; it prints only ids), and `plans_sql.py`
turns the catalog plus those ids into idempotent SQL for `commercedb` (`--fake-refs` for a local stack, `--undo` to remove it).
Billing stays off until the commerce env flags are set; see `claude-dev/2026-12-09-product-commitment/followups.md`.

`SEED_NO_ADMIN=1` lets the loader build and submit courses as the instructors only; an admin then approves them in the admin
console (the approval needs a fresh TOTP step-up) and the loader is run again to enrol the sample learners.
