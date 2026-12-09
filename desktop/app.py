import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import queue
import tkinter as tk
from tkinter import filedialog, messagebox, simpledialog, ttk

from PIL import ImageTk

from replay import analyse, export_bytes, kitti_sample, load_clip, load_evidence, overlay, save
from trajectory import Trajectory, analyse_trajectory, load_trajectory

ROOT = Path(__file__).resolve().parent
SAMPLES = {"提醒策略片段": ("reminders.csv", 99), "短时距片段": ("short-104.csv", 104),
           "正常跟车片段": ("normal-100.csv", 100)}
SAMPLE_KEYS = dict(zip(("reminders", "short", "normal"), SAMPLES))
TIMING = {"now": "即时提醒", "defer": "行程后提醒", "silent": "安静记录"}
FEEDBACK = {"WRONG": "不准确", "WRONG_LEAD": "前车选错了", "WRONG_GAP": "距离有疑问",
            "BAD_TIMING": "提醒时机不合适", "RIGHT": "说得对", "EARLY": "太早", "LOUD": "太吵"}
FEEDBACK_ALIASES = {"WRONG_EVENT": "WRONG", "TOO_EARLY": "EARLY", "TOO_NOISY": "LOUD"}


class Player:
    def __init__(self, window, sample):
        self.root = window
        self.sample = sample
        self.clip = self.report = None
        self.playing = False
        self.position = 0
        self.timer = None
        self.mailbox = queue.Queue()
        self.pool = ThreadPoolExecutor(1)
        self.evidence = {}
        self.evidence_label = "车速证据未导入"
        self.working = False
        self.feedback = {}
        self.notice = tk.StringVar()
        self.notice_until = 0
        self.compare = tk.BooleanVar(value=False)
        self.status = tk.StringVar(value="打开视频、连续图片或本机 KITTI 片段")
        self.details = tk.StringVar(value="等待载入道路画面")
        window.title("驭见 · 道路回放")
        window.geometry("1150x690")
        window.minsize(850,600)
        window.configure(background="#edf2ed")
        style = ttk.Style(window)
        style.configure("TButton", padding=(7,5))
        shell = ttk.Frame(window,padding=16)
        shell.pack(fill="both",expand=True)
        ttk.Label(shell,text="驭见 · 道路回放",font=("Microsoft YaHei UI",22,"bold")).pack(anchor="w")
        tools = ttk.Frame(shell)
        tools.pack(fill="x",pady=(12,8))
        self.open_buttons = []
        for label, command in (("打开视频", self.open_video), ("打开图片目录",self.open_frames),
                               ("载入 KITTI",self.open_sample),("导入证据 CSV",self.open_evidence)):
            button = ttk.Button(tools,text=label,command=command)
            button.pack(side="left",padx=(0,7))
            self.open_buttons.append(button)
        ttk.Checkbutton(tools,text="并排对比旧模型",variable=self.compare,command=self.change_model).pack(side="left")
        self.export_button = ttk.Button(tools,text="导出给 Android",command=self.export,state="disabled")
        self.export_button.pack(side="right")
        trajectory_tools = ttk.Frame(shell)
        trajectory_tools.pack(fill="x", pady=(0, 8))
        for label, (name, ego) in SAMPLES.items():
            button = ttk.Button(trajectory_tools, text=label,
                                command=lambda name=name, ego=ego: self.open_trajectory(ROOT/"trajectories"/name, ego))
            button.pack(side="left", padx=(0, 7))
            self.open_buttons.append(button)
        for label, action in (("导入 US-101 轨迹", self.choose_trajectory), ("载入 Android 反馈", self.open_feedback)):
            button = ttk.Button(trajectory_tools, text=label, command=action)
            button.pack(side="left", padx=(0, 7))
            self.open_buttons.append(button)
        self.filter = ttk.Combobox(trajectory_tools, state="readonly", width=16, values=["全部记录", *FEEDBACK.values()])
        self.filter.current(0)
        self.filter.pack(side="right")
        self.filter.bind("<<ComboboxSelected>>", lambda _: self.render_events())
        self.canvas = tk.Canvas(shell,background="#152d27",highlightthickness=0,height=225)
        self.canvas.pack(fill="both",expand=True)
        self.canvas.bind("<Configure>",lambda _: self.render())
        self.slider = tk.Scale(shell,from_=0,to=0,orient="horizontal",showvalue=False,command=self.scrub)
        self.slider.pack(fill="x")
        controls = ttk.Frame(shell)
        controls.pack(fill="x",pady=(2,6))
        ttk.Button(controls,text="上一帧",command=lambda:self.step(-1)).pack(side="left")
        self.play_button = ttk.Button(controls,text="播放",command=self.play)
        self.play_button.pack(side="left",padx=6)
        ttk.Button(controls,text="下一帧",command=lambda:self.step(1)).pack(side="left")
        self.rate = ttk.Combobox(controls,state="readonly",width=6,values=["0.5","1","2","4"])
        self.rate.set("1")
        self.rate.pack(side="left",padx=10)
        ttk.Label(controls,text="倍速").pack(side="left")
        ttk.Label(shell,textvariable=self.details,wraplength=1060).pack(fill="x",pady=(1,6))
        ttk.Label(shell,textvariable=self.notice,foreground="#704c16").pack(fill="x")
        timeline = ttk.Frame(shell)
        timeline.pack(fill="x")
        scroll = ttk.Scrollbar(timeline)
        scroll.pack(side="right", fill="y")
        self.listbox = tk.Listbox(timeline,height=5,font=("Microsoft YaHei UI",10),
                                  exportselection=False,yscrollcommand=scroll.set)
        self.listbox.pack(side="left", fill="x", expand=True)
        scroll.configure(command=self.listbox.yview)
        self.listbox.bind("<<ListboxSelect>>",self.jump)
        ttk.Label(shell,textvariable=self.status).pack(fill="x",pady=(8,0))
        window.after(80,self.poll)
        window.protocol("WM_DELETE_WINDOW",self.close)

    def close(self):
        self.pool.shutdown(wait=False,cancel_futures=True)
        self.root.destroy()

    def start(self, loader):
        self.stop()
        if self.working:
            return
        self.working = True
        self.status.set("正在读取并分析片段…")
        for button in self.open_buttons:
            button.state(["disabled"])
        self.export_button.state(["disabled"])
        use_compare = self.compare.get()
        supplied = self.evidence

        def worker():
            try:
                clip = loader()
                report = analyse_trajectory(clip) if isinstance(clip, Trajectory) else analyse(
                    clip,supplied,use_compare,lambda n,t:self.mailbox.put(("progress",(n,t))))
                self.mailbox.put(("done",(clip,report)))
            except Exception as exc:
                self.mailbox.put(("error",str(exc)))
        self.pool.submit(worker)

    def poll(self):
        try:
            while True:
                mode, value = self.mailbox.get_nowait()
                if mode == "progress":
                    self.status.set(f"正在分析 {value[0]} / {value[1]} 帧…")
                    continue
                self.working = False
                for button in self.open_buttons:
                    button.state(["!disabled"])
                if mode == "done":
                    self.clip,self.report = value
                    self.position = 0
                    self.slider.configure(to=len(self.clip.frames)-1)
                    self.slider.set(0)
                    self.feedback = {}
                    self.filter.current(0)
                    self.render_events()
                    self.notice.set("")
                    self.render()
                    self.status.set(f"{self.clip.public_source}  ·  {len(self.clip.frames)} 帧  ·  {self.evidence_label}")
                else:
                    self.status.set("分析失败，请重新选择数据")
                    messagebox.showerror("读取失败",value)
                if self.report:
                    self.export_button.state(["!disabled"])
        except queue.Empty:
            pass
        self.root.after(80,self.poll)

    def new_clip(self, loader):
        self.evidence = {}
        self.evidence_label = "车速证据未导入"
        self.start(loader)

    def open_trajectory(self, path, ego):
        self.evidence = {}
        self.evidence_label = "俯视轨迹 · 净车距由同帧车头位置和前车车长计算"
        self.start(lambda: load_trajectory(path, ego))

    def choose_trajectory(self):
        path = filedialog.askopenfilename(filetypes=[("NGSIM CSV", "*.csv")])
        if path:
            ego = simpledialog.askinteger("选择跟车车辆", "输入 CSV 中的 Vehicle_ID", minvalue=1)
            if ego is not None:
                self.open_trajectory(Path(path), ego)

    def open_feedback(self):
        if not self.report:
            messagebox.showinfo("反馈复核", "请先载入对应的道路片段")
            return
        path = filedialog.askopenfilename(filetypes=[("Android 本地数据导出", "*.json")])
        if not path:
            return
        try:
            data = json.loads(Path(path).read_text(encoding="utf-8-sig"))
            trip_id = "road-" + hashlib.sha256(export_bytes(self.clip, self.report)).hexdigest()
            trip = next((t for t in data["trips"] if t["id"] == trip_id), None)
            if trip is None:
                raise ValueError("反馈文件中没有这个版本的回放，请打开当时导入 Android 的片段")
            if "events" in trip:
                choices = {item["id"]: item.get("feedback") for item in trip["events"]}
            else:
                choices = {item["eventId"]: item["choice"] for item in data["feedback"]}
            self.feedback = {}
            for event in self.report["events"]:
                value = choices.get(f'{trip_id}-{event["index"]}')
                self.feedback[event["index"]] = FEEDBACK.get(FEEDBACK_ALIASES.get(value, value), "")
            self.filter.current(0)
            self.render_events()
            self.status.set(f"已载入 {sum(bool(value) for value in self.feedback.values())} 条反馈")
        except (OSError, ValueError, KeyError, TypeError) as exc:
            messagebox.showerror("反馈读取失败", str(exc))

    def render_events(self):
        self.listbox.delete(0, tk.END)
        self.visible_events = []
        if not self.report:
            return
        for event in self.report["events"]:
            feedback = self.feedback.get(event["index"], "")
            if self.filter.current() > 0 and self.filter.get() != feedback:
                continue
            self.visible_events.append(event)
            if self.report["version"] == 2:
                frames = self.report["frames"]
                start = frames[event["start_index"]]["timestamp_ms"]/1000
                end = frames[event["end_index"]]["timestamp_ms"]/1000
                label = (f'{start:.1f}–{end:.1f}s  疑似短时距 · 持续 {end-start:.1f}s · '
                         f'前车 {event["track_id"]} · {TIMING[event["timing"]]}（决定于 {event["timestamp_ms"]/1000:.1f}s）')
            else:
                label = f'{event["timestamp_ms"]/1000:6.2f}s    帧 {event["frame_number"]}    {event["reason"]}'
            self.listbox.insert(tk.END, f"{label}   ·   {feedback}" if feedback else label)

    def open_sample(self):
        path = self.sample
        if not (path/"clips-manifest.json").is_file():
            selected = filedialog.askdirectory(title="选择含 clips-manifest.json 的 KITTI 目录")
            if not selected:
                return
            path = Path(selected)
        sequence = simpledialog.askstring("KITTI 路段","输入序列号，例如 0007、0008、0015、0017",initialvalue="0007")
        if sequence:
            self.new_clip(lambda:kitti_sample(path,sequence.strip()))

    def calibration(self):
        raw = simpledialog.askstring("相机标定","可输入 fx, fy, cx, cy。留空继续。")
        if not raw:
            return None
        import math
        values = tuple(map(float, raw.replace("，",",").split(",")))
        if len(values)!=4 or not all(map(math.isfinite,values)) or min(values[:2])<=0:
            raise ValueError("相机标定需要四个有效数值")
        return values

    def open_video(self):
        path = filedialog.askopenfilename(filetypes=[("视频","*.mp4 *.avi *.mov *.mkv"),("所有文件","*.*")])
        if path:
            self.prompt_clip(path,None)

    def open_frames(self):
        path = filedialog.askdirectory()
        if path:
            fps = simpledialog.askfloat("图片序列","请输入原始帧率",initialvalue=10,minvalue=.1,maxvalue=240)
            if fps:
                self.prompt_clip(path,fps)

    def prompt_clip(self,path,fps):
        try:
            cal = self.calibration()
            self.new_clip(lambda:load_clip(path,fps or 10,cal))
        except ValueError as exc:
            messagebox.showerror("标定输入有误",str(exc))

    def open_evidence(self):
        if not self.clip:
            messagebox.showinfo("导入证据","请先打开片段")
            return
        if isinstance(self.clip, Trajectory):
            messagebox.showinfo("导入证据", "轨迹片段已使用同帧速度和净车距")
            return
        path = filedialog.askopenfilename(filetypes=[("CSV 文件","*.csv")])
        if path:
            try:
                self.evidence = load_evidence(path)
                self.evidence_label = f"已导入 {len(self.evidence)} 条对齐证据"
                self.start(lambda:self.clip)
            except (ValueError, KeyError, OSError) as exc:
                messagebox.showerror("CSV 读取失败",str(exc))

    def change_model(self):
        if self.clip and not isinstance(self.clip, Trajectory) and not self.working:
            self.start(lambda:self.clip)

    def export(self):
        path = filedialog.asksaveasfilename(defaultextension=".json",initialfile="yujian-road-replay.json")
        if path:
            try:
                save(self.clip,self.report,Path(path))
                self.status.set(f"已导出 {Path(path).name}")
            except (ValueError,OSError) as exc:
                messagebox.showerror("导出失败",str(exc))

    def render(self):
        self.canvas.delete("all")
        width,height = self.canvas.winfo_width(),self.canvas.winfo_height()
        if not self.report:
            self.canvas.create_text(width//2,height//2,text="载入片段后在此显示道路画面",fill="#d9eedb",font=("Microsoft YaHei UI",13))
            return
        frame = self.report["frames"][self.position]
        img = self.clip.frames[self.position]
        compare = "old_detections" in frame
        self.photos = []
        for i, old in enumerate((True,False) if compare else (False,)):
            picture = overlay(img,frame,old)
            slot = width/(2 if compare else 1)
            picture.thumbnail((max(1,int(slot-12)),max(1,height-38)))
            self.photos.append(ImageTk.PhotoImage(picture))
            x = int(slot*(i+.5))
            caption = "青色为本车 · 黄绿色为数据标注前车" if isinstance(self.clip, Trajectory) else (
                "旧模型" if old else "当前模型  ·  青色为车辆  ·  黄绿色为候选前车")
            self.canvas.create_text(x,16,text=caption,fill="#d9eedb")
            self.canvas.create_image(x,(height+24)//2,image=self.photos[-1])
        depth = f'{frame["depth_m"]:.1f} 米' if frame["depth_m"] is not None else "未知"
        speed = f'{frame["speed_mps"]*3.6:.1f} km/h' if frame["speed_mps"] is not None else "未知"
        headway = f'{frame["headway_s"]:.2f} 秒' if frame["headway_s"] is not None else "无法判断"
        if isinstance(self.clip, Trajectory):
            gap = f'{frame["gap_m"]:.2f} 米' if frame["gap_m"] is not None else "未知"
            self.details.set(f'帧 {frame["frame_number"]}   {frame["timestamp_ms"]/1000:.2f} 秒   车速 {speed}   净间距 {gap}   时距 {headway}\n{frame["reason"]}')
        else:
            self.details.set(f'帧 {frame["frame_number"]}   {frame["timestamp_ms"]/1000:.2f} 秒   纵深 {depth}   车速 {speed}   时距 {headway}\n{frame["tracking_reason"]} · {frame["reason"]}')

    def scrub(self,value):
        if self.report and not self.working:
            index = min(len(self.clip.frames)-1,int(value))
            if index != self.position:
                self.position=index
                if self.playing:
                    match = next((e for e in self.report["events"] if e["index"] == index and e["timing"] == "now"), None)
                    if match:
                        self.notice.set(f'{match["timestamp_ms"]/1000:.1f}s 回放提示 · 请留出跟车距离')
                        self.notice_until = match["timestamp_ms"] + 2000
                    elif self.notice_until and self.report["frames"][index]["timestamp_ms"] >= self.notice_until:
                        self.notice.set("")
                        self.notice_until = 0
                elif self.report["version"] == 2:
                    self.notice.set("")
                self.render()

    def jump(self,_event):
        selected = self.listbox.curselection()
        if selected and not self.working:
            self.stop()
            event = self.visible_events[selected[0]]
            self.slider.set(event["index"])
            self.root.after_idle(lambda: self.notice.set(event.get("timing_reason", "")))

    def step(self,delta):
        self.stop()
        if self.clip:
            self.slider.set(max(0,min(len(self.clip.frames)-1,self.position+delta)))

    def stop(self):
        self.playing = False
        self.play_button.configure(text="播放")
        if self.timer is not None:
            self.root.after_cancel(self.timer)
            self.timer = None

    def play(self):
        if self.playing:
            self.stop()
        elif self.clip and not self.working:
            if self.position == len(self.clip.frames)-1:
                self.slider.set(0)
            self.playing=True
            self.notice.set("")
            self.notice_until = 0
            self.play_button.configure(text="暂停")
            self.tick()

    def tick(self):
        self.timer=None
        if not self.playing or self.position >= len(self.clip.frames)-1:
            if self.playing and self.report["version"] == 2:
                deferred = sum(e["timing"] == "defer" for e in self.report["events"])
                self.root.after_idle(lambda: self.notice.set(f"回放结束 · {deferred} 条留到行程后复盘"))
            self.stop()
            return
        self.slider.set(self.position+1)
        self.timer=self.root.after(max(1,round(1000/self.clip.fps/float(self.rate.get()))),self.tick)


def main():
    parser=argparse.ArgumentParser()
    local_sample = ROOT / "kitti-sample"
    workspace_sample = next((parent / "work" / "kitti-tracking" for parent in ROOT.parents
                             if (parent / "work" / "kitti-tracking").is_dir()), local_sample)
    parser.add_argument("--kitti",type=Path,default=local_sample if local_sample.is_dir() else workspace_sample)
    parser.add_argument("--sequence",default="0007")
    parser.add_argument("--export",type=Path)
    parser.add_argument("--compare",action="store_true")
    parser.add_argument("--trajectory", choices=SAMPLE_KEYS)
    args=parser.parse_args()
    trajectory = SAMPLES[SAMPLE_KEYS[args.trajectory]] if args.trajectory else None
    if args.export:
        if trajectory:
            name, ego = trajectory
            clip = load_trajectory(ROOT/"trajectories"/name, ego)
            report = analyse_trajectory(clip)
        else:
            clip=kitti_sample(args.kitti,args.sequence)
            report=analyse(clip,compare=args.compare)
        save(clip,report,args.export)
        print(f'{len(report["frames"])} frames, {len(report["events"])} events')
    else:
        root=tk.Tk()
        player = Player(root,args.kitti)
        if trajectory:
            name, ego = trajectory
            player.open_trajectory(ROOT/"trajectories"/name, ego)
        root.mainloop()


if __name__=="__main__":
    main()
