from __future__ import annotations

import queue
import threading
from pathlib import Path
from tkinter import BOTH, END, HORIZONTAL, LEFT, RIGHT, VERTICAL, Canvas, Listbox, StringVar, Text, Tk, filedialog, messagebox
from tkinter import ttk

from PIL import Image, ImageTk

from .ffmpeg_utils import FFmpegError, ffmpeg_path, ffprobe_path
from .operations import (
    auto_delete_clip,
    auto_delete_range,
    convert_to_vertical,
    delete_segments,
    extract_segment,
    find_similar_clip,
    find_similar_range,
    preview_frame,
    probe_video,
    temp_preview_path,
)
from .timecode import format_time, parse_segments, parse_time


class VideoToolApp:
    def __init__(self, root: Tk) -> None:
        self.root = root
        self.root.title("VideoTool - FFmpeg 视频处理")
        self.root.geometry("1180x780")
        self.root.minsize(980, 680)

        self.video_path: Path | None = None
        self.clip_path: Path | None = None
        self.output_dir = Path.cwd() / "out"
        self.meta = None
        self.current_time = 0.0
        self.is_playing = False
        self.photo = None
        self.preview_token = 0
        self.preview_after = None
        self.dragging = False
        self.job_queue: queue.Queue[tuple[str, object, object]] = queue.Queue()
        self.job_running = False

        self._configure_style()
        self._build()
        self._poll_jobs()
        self._set_initial_status()

    def _configure_style(self) -> None:
        style = ttk.Style()
        style.theme_use("clam")
        self.root.configure(bg="#101418")
        style.configure(".", background="#101418", foreground="#e8edf2", fieldbackground="#1a222b")
        style.configure("TFrame", background="#101418")
        style.configure("Panel.TFrame", background="#151b22")
        style.configure("TLabel", background="#101418", foreground="#e8edf2")
        style.configure("Muted.TLabel", background="#101418", foreground="#9aa8b6")
        style.configure("Panel.TLabel", background="#151b22", foreground="#e8edf2")
        style.configure("TButton", background="#243140", foreground="#f6f8fb", borderwidth=0, padding=(10, 7))
        style.map("TButton", background=[("active", "#2f4053"), ("pressed", "#1f2b38")])
        style.configure("Accent.TButton", background="#2d6cdf", foreground="#ffffff")
        style.map("Accent.TButton", background=[("active", "#3a7df1"), ("pressed", "#2358b7")])
        style.configure("Danger.TButton", background="#b23b4b", foreground="#ffffff")
        style.map("Danger.TButton", background=[("active", "#c54c5d"), ("pressed", "#92303d")])
        style.configure("TEntry", borderwidth=0, padding=(7, 5))
        style.configure("TCombobox", borderwidth=0, padding=(7, 5))
        style.configure("Horizontal.TScale", background="#101418", troughcolor="#283442")

    def _build(self) -> None:
        top = ttk.Frame(self.root, padding=12)
        top.pack(fill="x")

        ttk.Button(top, text="打开视频", style="Accent.TButton", command=self.open_video).pack(side=LEFT, padx=(0, 8))
        ttk.Button(top, text="选择样本片段", command=self.open_clip).pack(side=LEFT, padx=(0, 8))
        ttk.Button(top, text="输出目录", command=self.choose_output_dir).pack(side=LEFT, padx=(0, 12))

        self.video_label = ttk.Label(top, text="未打开视频", style="Muted.TLabel")
        self.video_label.pack(side=LEFT, fill="x", expand=True)

        main = ttk.Frame(self.root, padding=(12, 0, 12, 12))
        main.pack(fill=BOTH, expand=True)

        left = ttk.Frame(main, style="Panel.TFrame", padding=12)
        left.pack(side=LEFT, fill=BOTH, expand=True, padx=(0, 10))

        self.preview = Canvas(left, bg="#05070a", highlightthickness=0, height=410)
        self.preview.pack(fill=BOTH, expand=True)
        self.preview.create_text(390, 205, text="打开视频后显示预览", fill="#7e8b99", font=("Microsoft YaHei UI", 14))

        controls = ttk.Frame(left, style="Panel.TFrame", padding=(0, 10, 0, 0))
        controls.pack(fill="x")
        ttk.Button(controls, text="上一帧", command=lambda: self.step_frame(-1)).pack(side=LEFT, padx=(0, 6))
        self.play_button = ttk.Button(controls, text="播放", style="Accent.TButton", command=self.toggle_play)
        self.play_button.pack(side=LEFT, padx=(0, 6))
        ttk.Button(controls, text="下一帧", command=lambda: self.step_frame(1)).pack(side=LEFT, padx=(0, 12))
        self.time_label = ttk.Label(controls, text="00:00:00 / 00:00:00", style="Panel.TLabel")
        self.time_label.pack(side=LEFT)

        self.timeline = Canvas(left, height=78, bg="#121820", highlightthickness=0)
        self.timeline.pack(fill="x", pady=(12, 0))
        self.timeline.bind("<Button-1>", self._timeline_seek)
        self.timeline.bind("<B1-Motion>", self._timeline_seek)
        self.timeline.bind("<Configure>", lambda _event: self.draw_timeline())

        right = ttk.Frame(main, style="Panel.TFrame", padding=12, width=360)
        right.pack(side=RIGHT, fill="y")
        right.pack_propagate(False)

        self.start_var = StringVar(value="00:00:00")
        self.end_var = StringVar(value="00:00:03")
        self.threshold_var = StringVar(value="0.82")
        self.fps_var = StringVar(value="2")
        self.size_var = StringVar(value="1080x1920")
        self.bg_var = StringVar(value="blur")

        self._section_label(right, "时间段")
        range_row = ttk.Frame(right, style="Panel.TFrame")
        range_row.pack(fill="x", pady=(0, 8))
        ttk.Entry(range_row, textvariable=self.start_var, width=14).pack(side=LEFT, fill="x", expand=True, padx=(0, 6))
        ttk.Entry(range_row, textvariable=self.end_var, width=14).pack(side=LEFT, fill="x", expand=True)

        mark_row = ttk.Frame(right, style="Panel.TFrame")
        mark_row.pack(fill="x", pady=(0, 8))
        ttk.Button(mark_row, text="设为开始", command=lambda: self._set_mark(self.start_var)).pack(side=LEFT, fill="x", expand=True, padx=(0, 6))
        ttk.Button(mark_row, text="设为结束", command=lambda: self._set_mark(self.end_var)).pack(side=LEFT, fill="x", expand=True)

        ttk.Button(right, text="添加到删除列表", command=self.add_current_segment).pack(fill="x", pady=(0, 8))
        self.segment_text = Text(right, height=5, bg="#0f151c", fg="#e8edf2", insertbackground="#ffffff", relief="flat")
        self.segment_text.pack(fill="x", pady=(0, 12))

        action_grid = ttk.Frame(right, style="Panel.TFrame")
        action_grid.pack(fill="x", pady=(0, 14))
        ttk.Button(action_grid, text="删除列表区间", style="Danger.TButton", command=self.delete_list_segments).grid(row=0, column=0, sticky="ew", padx=(0, 6), pady=(0, 6))
        ttk.Button(action_grid, text="提取当前区间", command=self.extract_current).grid(row=0, column=1, sticky="ew", pady=(0, 6))
        ttk.Button(action_grid, text="查找相似片段", command=self.find_similar).grid(row=1, column=0, sticky="ew", padx=(0, 6))
        ttk.Button(action_grid, text="识别并删除", style="Danger.TButton", command=self.auto_delete).grid(row=1, column=1, sticky="ew")
        action_grid.columnconfigure(0, weight=1)
        action_grid.columnconfigure(1, weight=1)

        self._section_label(right, "竖屏转换")
        vertical_row = ttk.Frame(right, style="Panel.TFrame")
        vertical_row.pack(fill="x", pady=(0, 8))
        ttk.Combobox(vertical_row, textvariable=self.size_var, values=["1080x1920", "720x1280", "608x1080"], state="readonly", width=12).pack(side=LEFT, padx=(0, 6))
        ttk.Combobox(vertical_row, textvariable=self.bg_var, values=["blur", "black"], state="readonly", width=9).pack(side=LEFT)
        ttk.Button(right, text="横屏转竖屏", style="Accent.TButton", command=self.convert_vertical).pack(fill="x", pady=(0, 14))

        self._section_label(right, "识别参数")
        param_row = ttk.Frame(right, style="Panel.TFrame")
        param_row.pack(fill="x", pady=(0, 10))
        ttk.Label(param_row, text="FPS", style="Panel.TLabel").pack(side=LEFT, padx=(0, 4))
        ttk.Entry(param_row, textvariable=self.fps_var, width=6).pack(side=LEFT, padx=(0, 12))
        ttk.Label(param_row, text="阈值", style="Panel.TLabel").pack(side=LEFT, padx=(0, 4))
        ttk.Entry(param_row, textvariable=self.threshold_var, width=8).pack(side=LEFT)

        self._section_label(right, "相似结果")
        self.result_list = Listbox(right, height=8, bg="#0f151c", fg="#e8edf2", selectbackground="#2d6cdf", relief="flat")
        self.result_list.pack(fill=BOTH, expand=True)

        bottom = ttk.Frame(self.root, padding=(12, 0, 12, 10))
        bottom.pack(fill="x")
        self.status_var = StringVar(value="准备就绪")
        ttk.Label(bottom, textvariable=self.status_var, style="Muted.TLabel").pack(side=LEFT, fill="x", expand=True)

    def _section_label(self, parent, text: str) -> None:
        ttk.Label(parent, text=text, style="Panel.TLabel", font=("Microsoft YaHei UI", 10, "bold")).pack(anchor="w", pady=(0, 8))

    def _set_initial_status(self) -> None:
        try:
            ffmpeg = ffmpeg_path()
            ffprobe = ffprobe_path()
            self.status_var.set(f"FFmpeg: {ffmpeg} | FFprobe: {ffprobe}")
        except FFmpegError as exc:
            self.status_var.set(str(exc))

    def open_video(self) -> None:
        path = filedialog.askopenfilename(
            title="选择视频",
            filetypes=[("Video files", "*.mp4 *.mov *.mkv *.avi *.webm *.m4v"), ("All files", "*.*")],
        )
        if not path:
            return
        try:
            self.meta = probe_video(path)
        except Exception as exc:
            messagebox.showerror("打开失败", str(exc))
            return
        self.video_path = Path(path)
        self.current_time = 0.0
        self.video_label.configure(
            text=f"{self.video_path.name}  {self.meta.width}x{self.meta.height}  {format_time(self.meta.duration)}  {self.meta.fps:.2f}fps"
        )
        self.end_var.set(format_time(min(3.0, self.meta.duration)))
        self.status_var.set("视频已打开")
        self.draw_timeline()
        self.schedule_preview(immediate=True)

    def open_clip(self) -> None:
        path = filedialog.askopenfilename(
            title="选择样本片段",
            filetypes=[("Video files", "*.mp4 *.mov *.mkv *.avi *.webm *.m4v"), ("All files", "*.*")],
        )
        if path:
            self.clip_path = Path(path)
            self.status_var.set(f"样本片段: {self.clip_path.name}")

    def choose_output_dir(self) -> None:
        path = filedialog.askdirectory(title="选择输出目录", initialdir=self.output_dir)
        if path:
            self.output_dir = Path(path)
            self.status_var.set(f"输出目录: {self.output_dir}")

    def _set_mark(self, var: StringVar) -> None:
        var.set(format_time(self.current_time))

    def _current_range(self) -> tuple[float, float]:
        return parse_time(self.start_var.get()), parse_time(self.end_var.get())

    def add_current_segment(self) -> None:
        try:
            start, end = self._current_range()
            if end <= start:
                raise ValueError("结束时间必须大于开始时间")
        except Exception as exc:
            messagebox.showerror("时间段错误", str(exc))
            return
        self.segment_text.insert(END, f"{format_time(start)}-{format_time(end)}\n")
        self.draw_timeline()

    def _all_segments_text(self) -> str:
        text = self.segment_text.get("1.0", END).strip()
        if text:
            return text
        start, end = self._current_range()
        return f"{start}-{end}"

    def _output_path(self, suffix: str) -> Path:
        if not self.video_path:
            raise ValueError("请先打开视频")
        self.output_dir.mkdir(parents=True, exist_ok=True)
        return self.output_dir / f"{self.video_path.stem}_{suffix}.mp4"

    def delete_list_segments(self) -> None:
        if not self._require_video():
            return
        try:
            segments = parse_segments(self._all_segments_text(), self.meta.duration)
            output = self._output_path("deleted")
        except Exception as exc:
            messagebox.showerror("删除失败", str(exc))
            return
        self._run_job("正在删除区间...", lambda: delete_segments(self.video_path, output, segments), lambda result: self._done_file("已保存", result))

    def extract_current(self) -> None:
        if not self._require_video():
            return
        try:
            start, end = self._current_range()
            output = self._output_path(f"clip_{int(start * 1000)}_{int(end * 1000)}")
        except Exception as exc:
            messagebox.showerror("提取失败", str(exc))
            return
        self._run_job("正在提取片段...", lambda: extract_segment(self.video_path, output, start, end), lambda result: self._done_file("已保存", result))

    def convert_vertical(self) -> None:
        if not self._require_video():
            return
        try:
            width, height = [int(item) for item in self.size_var.get().split("x", 1)]
            output = self._output_path(f"vertical_{width}x{height}")
        except Exception as exc:
            messagebox.showerror("转换失败", str(exc))
            return
        self._run_job(
            "正在转换竖屏...",
            lambda: convert_to_vertical(self.video_path, output, width, height, self.bg_var.get()),
            lambda result: self._done_file("已保存", result),
        )

    def find_similar(self) -> None:
        if not self._require_video():
            return
        try:
            fps = float(self.fps_var.get())
            threshold = float(self.threshold_var.get())
            if self.clip_path:
                work = lambda: find_similar_clip(self.video_path, self.clip_path, fps, threshold)
            else:
                start, end = self._current_range()
                work = lambda: find_similar_range(self.video_path, start, end, fps, threshold)
        except Exception as exc:
            messagebox.showerror("识别失败", str(exc))
            return
        self._run_job("正在识别相似片段...", work, self._show_matches)

    def auto_delete(self) -> None:
        if not self._require_video():
            return
        try:
            fps = float(self.fps_var.get())
            threshold = float(self.threshold_var.get())
            output = self._output_path("auto_deleted")
            if self.clip_path:
                work = lambda: auto_delete_clip(self.video_path, output, self.clip_path, fps, threshold)
            else:
                start, end = self._current_range()
                work = lambda: auto_delete_range(self.video_path, output, start, end, fps, threshold)
        except Exception as exc:
            messagebox.showerror("自动删除失败", str(exc))
            return
        self._run_job("正在识别并删除...", work, lambda matches: self._auto_delete_done(output, matches))

    def _show_matches(self, matches) -> None:
        self.result_list.delete(0, END)
        for match in matches:
            self.result_list.insert(
                END,
                f"{format_time(match.start)} - {format_time(match.end)}    score {match.score:.3f}",
            )
        self.status_var.set(f"识别完成：{len(matches)} 个匹配")
        self.draw_timeline(matches=[(item.start, item.end) for item in matches])

    def _auto_delete_done(self, output: Path, matches) -> None:
        self._show_matches(matches)
        self.status_var.set(f"已识别并删除 {len(matches)} 个片段，保存到 {output}")

    def _done_file(self, label: str, path: Path) -> None:
        self.status_var.set(f"{label}: {path}")

    def _require_video(self) -> bool:
        if not self.video_path or not self.meta:
            messagebox.showinfo("需要视频", "请先打开一个视频")
            return False
        return True

    def _run_job(self, label: str, func, on_done=None) -> None:
        if self.job_running:
            messagebox.showinfo("任务进行中", "请等待当前任务完成")
            return
        self.job_running = True
        self.status_var.set(label)

        def worker() -> None:
            try:
                result = func()
                self.job_queue.put(("ok", result, on_done))
            except Exception as exc:
                self.job_queue.put(("error", exc, None))

        threading.Thread(target=worker, daemon=True).start()

    def _poll_jobs(self) -> None:
        try:
            while True:
                kind, payload, callback = self.job_queue.get_nowait()
                self.job_running = False
                if kind == "error":
                    self.status_var.set("任务失败")
                    messagebox.showerror("任务失败", str(payload))
                elif callback:
                    try:
                        callback(payload)
                    except Exception as exc:
                        self.status_var.set("任务完成，但界面更新失败")
                        messagebox.showerror("界面更新失败", str(exc))
                else:
                    self.status_var.set("任务完成")
        except queue.Empty:
            pass
        self.root.after(100, self._poll_jobs)

    def schedule_preview(self, immediate: bool = False) -> None:
        if not self.video_path:
            return
        if self.preview_after:
            self.root.after_cancel(self.preview_after)
        delay = 1 if immediate else 120
        self.preview_after = self.root.after(delay, self._load_preview)

    def _load_preview(self) -> None:
        self.preview_after = None
        if not self.video_path:
            return
        self.preview_token += 1
        token = self.preview_token
        path = temp_preview_path()
        time_sec = self.current_time

        def worker() -> None:
            try:
                preview_frame(self.video_path, path, time_sec)
                self.root.after(0, lambda: self._render_preview(path, token))
            except Exception as exc:
                self.root.after(0, lambda: self.status_var.set(f"预览失败: {exc}"))

        threading.Thread(target=worker, daemon=True).start()
        self._update_time_label()

    def _render_preview(self, path: Path, token: int) -> None:
        if token != self.preview_token or not path.exists():
            return
        image = Image.open(path)
        canvas_w = max(1, self.preview.winfo_width())
        canvas_h = max(1, self.preview.winfo_height())
        image.thumbnail((canvas_w, canvas_h), Image.Resampling.LANCZOS)
        self.photo = ImageTk.PhotoImage(image)
        self.preview.delete("all")
        self.preview.create_image(canvas_w // 2, canvas_h // 2, image=self.photo, anchor="center")

    def toggle_play(self) -> None:
        if not self._require_video():
            return
        self.is_playing = not self.is_playing
        self.play_button.configure(text="暂停" if self.is_playing else "播放")
        if self.is_playing:
            self._play_tick()

    def _play_tick(self) -> None:
        if not self.is_playing or not self.meta:
            return
        self.current_time += min(0.2, 1.0 / max(1.0, self.meta.fps) * 5)
        if self.current_time >= self.meta.duration:
            self.current_time = self.meta.duration
            self.is_playing = False
            self.play_button.configure(text="播放")
        self.draw_timeline()
        self.schedule_preview(immediate=True)
        if self.is_playing:
            self.root.after(200, self._play_tick)

    def step_frame(self, direction: int) -> None:
        if not self._require_video():
            return
        step = 1.0 / max(1.0, self.meta.fps)
        self.current_time = min(max(0.0, self.current_time + direction * step), self.meta.duration)
        self.draw_timeline()
        self.schedule_preview(immediate=True)

    def _timeline_seek(self, event) -> None:
        if not self.meta:
            return
        width = max(1, self.timeline.winfo_width())
        ratio = min(max(event.x / width, 0.0), 1.0)
        self.current_time = ratio * self.meta.duration
        self.draw_timeline()
        self.schedule_preview()

    def _update_time_label(self) -> None:
        duration = self.meta.duration if self.meta else 0.0
        self.time_label.configure(text=f"{format_time(self.current_time)} / {format_time(duration)}")

    def draw_timeline(self, matches: list[tuple[float, float]] | None = None) -> None:
        self.timeline.delete("all")
        width = max(1, self.timeline.winfo_width())
        height = max(1, self.timeline.winfo_height())
        y = height // 2
        self.timeline.create_rectangle(0, y - 8, width, y + 8, fill="#25313f", outline="")
        if self.meta:
            duration = max(0.001, self.meta.duration)
            try:
                segments = parse_segments(self.segment_text.get("1.0", END), duration)
            except Exception:
                segments = []
            for start, end in segments:
                x1 = int(start / duration * width)
                x2 = int(end / duration * width)
                self.timeline.create_rectangle(x1, y - 16, x2, y + 16, fill="#b23b4b", outline="")
            for start, end in matches or []:
                x1 = int(start / duration * width)
                x2 = int(end / duration * width)
                self.timeline.create_rectangle(x1, y - 23, x2, y - 18, fill="#38b97c", outline="")
            x = int(self.current_time / duration * width)
            self.timeline.create_line(x, 10, x, height - 10, fill="#f7c948", width=2)
            self.timeline.create_oval(x - 5, y - 5, x + 5, y + 5, fill="#f7c948", outline="")
        self._update_time_label()


def main() -> None:
    root = Tk()
    app = VideoToolApp(root)
    root.mainloop()
