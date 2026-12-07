# Chạy Sagasu trên một VM Azure

Dùng VM Ubuntu x64 8 GiB RAM với Docker Engine và Docker Compose. Tạo DNS name label cho IP công khai của VM. Mở TCP `80` và `443` cho Caddy. Giới hạn SSH `22` theo IP của người vận hành. PostgreSQL, Spring Boot và FastAPI trao đổi qua mạng Docker.

## Triển khai lần đầu

1. Đưa phiên bản code cần demo lên VM. Tạo file cấu hình trong thư mục gốc của repo.

   ```bash
   install -m 600 deploy/azure/env.example .env.azure
   ```

2. Điền `.env.azure`. Đặt `SAGASU_PUBLIC_URL` thành địa chỉ HTTPS Azure đã cấp, bỏ dấu `/` cuối. Điền mailbox nhận OTP cho tài khoản quản trị, thông tin SMTP Gmail, và quyền đọc/ghi bucket R2 của bản demo. Dùng mật khẩu riêng cho database và tài khoản quản trị. Có thể dùng `openssl rand -hex 32` để tạo JWT secret và các mật khẩu riêng biệt.
3. Khởi động từ thư mục repo.

   ```bash
   docker compose --env-file .env.azure -f compose.azure.yml config -q
   docker compose --env-file .env.azure -f compose.azure.yml up -d --build
   docker compose --env-file .env.azure -f compose.azure.yml ps
   ```

Backend sẽ tạo schema, dữ liệu cấu hình nghiệp vụ và quản trị viên đầu tiên. Bài đăng, yêu cầu nhận đồ và báo cáo sẽ trống. Các lần khởi động sau giữ mật khẩu quản trị đã lưu trong database. Mở site HTTPS, đăng nhập nhận OTP và thử tải ảnh. Lần đầu, AI cần tải model. Cột trạng thái AI trong `compose ps` sẽ chuyển sang `healthy` khi YOLO và CLIP đều sẵn sàng.

## Thêm dữ liệu mẫu

Dùng UI để tạo tài khoản và đi qua luồng đăng bài, nhận đồ, bàn giao và báo cáo. Để nạp riêng bộ dữ liệu tìm kiếm lớn từ repo, tạo một tài khoản `USER` đang hoạt động và điền email đó vào `SAGASU_DATASET_OWNER_EMAIL` trong `.env.azure`. Khởi động lại backend để chạy bộ nạp.

```bash
docker compose --env-file .env.azure -f compose.azure.yml up -d backend
docker compose --env-file .env.azure -f compose.azure.yml logs -f backend
```

Bộ nạp gán bài mẫu cho tài khoản này và bỏ qua các mã bài mẫu đã tồn tại. Bucket R2 cần chứa các object được tham chiếu trong `r2_dataset_manifest.tsv.gz` để ảnh hiển thị. Khi nạp xong, để trống biến trên và chạy lại `up -d backend` để kết thúc chế độ nạp mẫu. Backend tự đồng bộ chỉ mục AI khi khởi động.

## Cập nhật code

Mỗi lần merge vào `main`, GitHub Actions (job `deploy-azure-vm`) tự SSH vào VM, cập nhật code và chạy lại `up -d --build`. Job cần các secret `AZURE_VM_HOST`, `AZURE_VM_USER`, `AZURE_VM_SSH_KEY`, và NSG phải cho GitHub runner vào port 22. Deploy tay: trên VM chạy `git pull --ff-only` rồi chạy lại lệnh `up -d --build`. Docker giữ các volume của PostgreSQL, AI và TLS. Dùng `pg_dump` để sao lưu PostgreSQL trước các lần cập nhật có thay đổi schema.

```bash
docker compose --env-file .env.azure -f compose.azure.yml exec -T postgres \
  pg_dump -U sagasu -d sagasu -Fc > "$HOME/sagasu-backup.dump"
```
