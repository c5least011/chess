# ChessLensOverlay (Android Kotlin + Root)

## Tính năng có sẵn trong skeleton
- Chụp màn hình root tốc độ cao (`screencap` raw RGBA buffer, không nén PNG)
- Tự nhận diện màn hình ngang / dọc & tỷ lệ bàn cờ (`BoardDetector.kt`)
- Engine kép: Stockfish local UCI (`assets/stockfish`) + fallback API (`chess-api.com`)
- Chỉnh nấc sức mạnh (Skill Level 5/10/15/20) & thời gian nghĩ tối đa (500ms..5000ms)
- Chế độ dự đoán nước tâm lí (heuristic MultiPV; cắm model Maia ONNX để dự đoán đúng theo Elo người)
- Vẽ mũi tên overlay xuyên chạm: Xanh (tốt nhất), Đỏ (đe doạ), Vàng nét đứt (bẫy tâm lí)
- Panel tròn nổi kéo thả được + nút Xoá highlight + bình luận tiếng Việt thời gian thực

## Bước hoàn thiện để build APK
1. Mở thư mục này bằng Android Studio (AGP 8.5+, JDK 17).
2. Tải binary `stockfish` biên dịch cho `arm64-v8a` -> đặt vào `app/src/main/assets/stockfish`.
3. Thay stub `classifyToFen()` trong `BoardDetector.kt` bằng model TFLite/ONNX nhận diện từng ô quân cờ (cờ vua/tướng/vây).
4. (Tuỳ chọn) Gắn `onnxruntime-android` + model Maia (`maia-1500.onnx`) thay thế heuristic tâm lí trong `EngineManager.kt`.
# chess
