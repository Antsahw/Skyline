//! A Java runtime in a process of its own: Horizon listens on a socket only it and the child
//! can reach, starts `java ... dev.horizonlab.bridge.remote.Child`, and accepts one connection
//! that proves itself with a token passed in the child's environment (never on its command
//! line, which other users can read). Then the two talk through a [`Peer`].
//!
//! Unix sockets where the platform has them in Rust's std (a file in a private folder);
//! loopback TCP elsewhere (Windows), with [`Config::tcp`] or when `HORIZON_REMOTE_TCP=1`. Either way the child
//! must send the token in its hello before anything else is read.
//!
//! The runtime's arguments travel in the welcome frame, in UTF-8.
//!
//! The child's stdout and stderr (log4j, mods' prints, crashes) become log lines prefixed
//! with the runtime's name; the last lines are kept for the error when it dies early.

use crate::heap;
use crate::peer::{Error, Handler, Peer};
use crate::trouble::{self, What, Why};
use crate::wire::Value;
use std::collections::VecDeque;
use std::io::{BufRead, BufReader, Read};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// The protocol both sides speak (`Wire.java`'s `PROTOCOL`).
pub const PROTOCOL: i32 = 1;

/// The child's entry point in the bridge jar.
pub const CHILD_MAIN: &str = "dev.horizonlab.bridge.remote.Child";

/// Where log lines go.
pub type Log = Arc<dyn Fn(&str) + Send + Sync>;

/// What [`spawn`] starts.
pub struct Config {
    /// A short name for log lines and files ("fabric-1.20.1").
    pub name: String,
    /// The `java` executable.
    pub java: PathBuf,
    /// Options before the class path (`-Xmx`, `-D...`).
    pub jvm_args: Vec<String>,
    pub class_path: Vec<PathBuf>,
    /// The class the child runs once connected (`dev.horizonlab.bridge.r120.Boot120`).
    pub runtime: String,
    /// A game's own main class and its arguments, in place of [`CHILD_MAIN`]: the game starts
    /// as its loader starts it (Forge's), and a mod in it connects back (`Child.serveInGame`),
    /// told where and as what by `HORIZON_REMOTE_CONNECT` and `HORIZON_REMOTE_RUNTIME`.
    pub main: Option<(String, Vec<String>)>,
    /// Its arguments.
    pub runtime_args: Vec<String>,
    /// The child's working folder, and where the socket file goes (`<dir>/remote/`).
    pub dir: PathBuf,
    /// Loopback TCP instead of a Unix socket (always so where std has no Unix sockets;
    /// `HORIZON_REMOTE_TCP=1` forces it too).
    pub tcp: bool,
    /// How long the child may take to connect (a cold JVM: about a second).
    pub connect_timeout: Duration,
    /// How long Horizon waits for any one frame from the child before giving up on it (a
    /// child stuck in a mod's code: Cobblemon 1.5 on Java 22+ waits forever). `None`: no limit.
    pub read_timeout: Option<Duration>,
    pub log: Log,
    /// A game that will never connect, from a line of its output: a loader showing its
    /// mod-loading error screen ([`crash_report`]) waits on it for good. `None`: only the
    /// child exiting or the timeout ends the wait.
    pub gives_up: Option<fn(&str) -> bool>,
    /// Variables the child has besides this process's.
    pub env: Vec<(String, String)>,
}

/// What a client of the mods' needs to start on a machine with no display (a server's): a GLFW that draws with no window
/// system at all (`tools/java_bridge/fetch_glfw.py`), in place of the game's own. Nothing where there is a display.
pub fn no_display_args(install: &std::path::Path) -> Vec<String> {
    let set = |name| std::env::var_os(name).is_some_and(|v| !v.is_empty());
    if !cfg!(target_os = "linux") || set("DISPLAY") || set("WAYLAND_DISPLAY") {
        return Vec::new();
    }
    let glfw = install.join("no-display/libglfw.so");
    if !glfw.is_file() {
        eprintln!(
            "no display here, and no {}: what these mods draw will be missing (python3 -I tools/java_bridge/fetch_glfw.py)",
            glfw.display()
        );
        return Vec::new();
    }
    vec![format!("-Dorg.lwjgl.glfw.libname={}", glfw.display())]
}

/// A ModLauncher game (Forge, NeoForge) that failed to load its mods: it saves a crash report
/// and shows its error screen, which no one sees in the hidden client.
pub fn crash_report(line: &str) -> bool {
    line.contains("Crash report saved to")
}

/// The lines that say why a ModLauncher game failed: its loader's FATAL lines, and its crash
/// report's description and exception.
fn why_line(line: &str) -> bool {
    // (The hidden game has no window to give an icon.)
    if line.contains("icons/icon_") {
        return false;
    }
    if line.contains("/FATAL]") {
        return !line.contains("Crash report saved to") && !line.contains("Preparing crash report");
    }
    if line.starts_with("Description: ") {
        return true;
    }
    // An exception's headline: `java.lang.IllegalStateException: ...`.
    let head = line.split(':').next().unwrap_or("");
    !head.is_empty()
        && !head.contains(' ')
        && head.contains('.')
        && (head.ends_with("Exception") || head.ends_with("Error"))
}

/// What the child said in its hello.
#[derive(Debug, Clone)]
pub struct Hello {
    pub runtime: String,
    pub java_version: String,
    pub pid: i64,
}

/// A running child.
pub struct Child {
    pub peer: Peer,
    pub hello: Hello,
    process: Arc<Mutex<std::process::Child>>,
    /// Told to end: its end is no crash.
    stopping: Arc<AtomicBool>,
    tail: Arc<Mutex<Tail>>,
}

const TAIL: usize = 40;

/// The child's last output lines, and those before them that say why it failed ([`trouble::telling`]).
#[derive(Default)]
struct Tail {
    telling: Vec<String>,
    last: VecDeque<String>,
}

impl Tail {
    fn push(&mut self, line: String) {
        if self.last.len() == TAIL
            && let Some(old) = self.last.pop_front()
            && self.telling.len() < 10
            && trouble::telling(&old)
        {
            self.telling.push(old);
        }
        self.last.push_back(line);
    }

    fn lines(&self) -> Vec<String> {
        self.telling.iter().chain(&self.last).cloned().collect()
    }
}

/// A token nobody else can guess: the OS's random bytes where there are some.
fn token() -> String {
    let mut bytes = [0u8; 16];
    let read = std::fs::File::open("/dev/urandom").and_then(|mut f| f.read_exact(&mut bytes));
    if read.is_err() {
        // No /dev/urandom (Windows): std's per-process random hash keys, mixed with the clock.
        use std::hash::{BuildHasher, Hasher};
        for chunk in bytes.chunks_mut(8) {
            let mut h = std::collections::hash_map::RandomState::new().build_hasher();
            h.write_u128(Instant::now().elapsed().as_nanos() ^ u128::from(std::process::id()));
            chunk.copy_from_slice(&h.finish().to_le_bytes()[..chunk.len()]);
        }
    }
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

enum Listener {
    #[cfg(unix)]
    Unix(std::os::unix::net::UnixListener, PathBuf),
    Tcp(std::net::TcpListener),
}

type Stream = (Box<dyn Read + Send>, Box<dyn std::io::Write + Send>);

impl Listener {
    fn bind(dir: &Path, name: &str, tcp: bool) -> Result<Listener, String> {
        let tcp = tcp || std::env::var("HORIZON_REMOTE_TCP").is_ok_and(|v| v == "1");
        #[cfg(unix)]
        if !tcp {
            use std::os::unix::fs::PermissionsExt;
            let folder = dir.join("remote");
            std::fs::create_dir_all(&folder).map_err(|e| format!("{}: {e}", folder.display()))?;
            // Only this user may connect: the folder is private.
            let _ = std::fs::set_permissions(&folder, std::fs::Permissions::from_mode(0o700));
            let path = folder.join(format!("{name}-{}.sock", std::process::id()));
            let _ = std::fs::remove_file(&path);
            // Socket paths are limited to ~100 bytes; a deep game folder falls back to TCP.
            if path.as_os_str().len() < 100 {
                let listener = std::os::unix::net::UnixListener::bind(&path)
                    .map_err(|e| format!("{}: {e}", path.display()))?;
                listener
                    .set_nonblocking(true)
                    .map_err(|e| format!("socket: {e}"))?;
                return Ok(Listener::Unix(listener, path));
            }
        }
        let _ = (dir, name, tcp);
        let listener =
            std::net::TcpListener::bind(("127.0.0.1", 0)).map_err(|e| format!("loopback: {e}"))?;
        listener
            .set_nonblocking(true)
            .map_err(|e| format!("socket: {e}"))?;
        Ok(Listener::Tcp(listener))
    }

    fn address(&self) -> String {
        match self {
            #[cfg(unix)]
            Listener::Unix(_, path) => format!("unix:{}", path.display()),
            Listener::Tcp(l) => format!(
                "tcp:{}",
                l.local_addr().map(|a| a.to_string()).unwrap_or_default()
            ),
        }
    }

    /// One connection, or `None` while nobody has connected yet.
    fn accept(&self, read_timeout: Option<Duration>) -> std::io::Result<Option<Stream>> {
        let result = match self {
            #[cfg(unix)]
            Listener::Unix(l, _) => l.accept().map(|(s, _)| {
                s.set_nonblocking(false)?;
                s.set_read_timeout(read_timeout)?;
                Ok::<Stream, std::io::Error>((Box::new(s.try_clone()?), Box::new(s)))
            }),
            Listener::Tcp(l) => l.accept().map(|(s, _)| {
                s.set_nonblocking(false)?;
                s.set_read_timeout(read_timeout)?;
                // Small frames go out at once: Nagle's delay would add ~40 ms to a call.
                s.set_nodelay(true)?;
                Ok::<Stream, std::io::Error>((Box::new(s.try_clone()?), Box::new(s)))
            }),
        };
        match result {
            Ok(stream) => stream.map(Some),
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => Ok(None),
            Err(e) => Err(e),
        }
    }
}

impl Drop for Listener {
    fn drop(&mut self) {
        #[cfg(unix)]
        if let Listener::Unix(_, path) = self {
            let _ = std::fs::remove_file(path);
        }
    }
}

/// The variables that move a process's OpenGL and Vulkan onto a laptop's discrete GPU (NVIDIA
/// PRIME render offload, Mesa's `DRI_PRIME`).
const OFFLOAD_VARIABLES: [&str; 4] = [
    "__NV_PRIME_RENDER_OFFLOAD",
    "__GLX_VENDOR_LIBRARY_NAME",
    "__VK_LAYER_NV_optimus",
    "DRI_PRIME",
];

/// Starts the child and waits for its hello.
pub fn spawn(config: &Config) -> Result<Child, String> {
    std::fs::create_dir_all(&config.dir).map_err(|e| format!("{}: {e}", config.dir.display()))?;
    let listener = Listener::bind(&config.dir, &config.name, config.tcp)?;
    let token = token();
    let class_path =
        std::env::join_paths(&config.class_path).map_err(|e| format!("class path: {e}"))?;
    let mut command = Command::new(&config.java);
    // Its heap sized by what it needed last time (R2), and the file its memory watch writes that to.
    let peak_file = heap::peak_file(&config.dir, &config.name);
    let jvm_args = heap::sized(&config.jvm_args, &config.dir, &config.log, &config.name);
    command
        .args(pause_options(&jvm_args))
        .args(share_options(&jvm_args))
        .args(trim_options(&jvm_args))
        .args(network_options(&jvm_args))
        .args(class_data_options(config))
        .args(&jvm_args)
        .arg("-cp")
        .arg(&class_path);
    match &config.main {
        None => {
            command
                .arg(CHILD_MAIN)
                .arg("--connect")
                .arg(listener.address())
                .arg("--runtime")
                .arg(&config.runtime);
        }
        Some((main, args)) => {
            command
                .arg(main)
                .args(args)
                .env("HORIZON_REMOTE_CONNECT", listener.address())
                .env("HORIZON_REMOTE_RUNTIME", &config.runtime);
        }
    }
    // The runtimes' own OpenGL (a 1.20.1 client's hidden window, drawing mods' items, mobs
    // and HUDs each tick) stays off the game's GPU: on a laptop the game is offloaded to the
    // discrete GPU, and a second context on it each tick made the game's frames reach the
    // screen late (shader animations stuttered, VSync halved the rate). Without the offload
    // variables OpenGL takes the GPU the display runs on. `HORIZON_JAVA_SAME_GPU=1` keeps them.
    if std::env::var("HORIZON_JAVA_SAME_GPU").as_deref() != Ok("1") {
        for name in OFFLOAD_VARIABLES {
            command.env_remove(name);
        }
    }
    // glibc's malloc keeps up to eight arenas a core for a process with many threads: in a JVM, hundreds of MB that
    // nothing uses (R4). A player's own setting wins.
    if std::env::var_os("MALLOC_ARENA_MAX").is_none() {
        command.env("MALLOC_ARENA_MAX", "2");
    }
    command.env("HORIZON_REMOTE_HEAP_PEAK", &peak_file);
    command.envs(config.env.iter().map(|(k, v)| (k, v)));
    command
        .current_dir(&config.dir)
        .env("HORIZON_REMOTE_TOKEN", &token)
        // A pipe closed at once, not the null device: a sandbox around the game may leave `/dev/null` out.
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    let mut process = command
        .spawn()
        .map_err(|e| format!("{}{}: {e}", crate::trouble::NO_JAVA, config.java.display()))?;
    drop(process.stdin.take());
    out_of_memory_first(process.id());
    yield_background(process.id());
    watch_resident(process.id(), &config.name, &config.log);
    let tail = Arc::new(Mutex::new(Tail::default()));
    let connected = Arc::new(AtomicBool::new(false));
    // What a game that gave up said (gives_up), and whether it did.
    let gave_up = Arc::new(Mutex::new((false, Vec::<String>::new())));
    for stream in [
        process
            .stdout
            .take()
            .map(|s| Box::new(s) as Box<dyn Read + Send>),
        process
            .stderr
            .take()
            .map(|s| Box::new(s) as Box<dyn Read + Send>),
    ]
    .into_iter()
    .flatten()
    {
        let log = config.log.clone();
        let tail = tail.clone();
        let gave_up = gave_up.clone();
        let gives_up = config.gives_up;
        let prefix = format!("[{}] ", config.name);
        let (name, connected) = (config.name.clone(), connected.clone());
        let _ = std::thread::Builder::new()
            .name(format!("{} output", config.name))
            .spawn(move || {
                for line in BufReader::new(stream).lines() {
                    let Ok(line) = line else { break };
                    // A headless client's sound engine names every vanilla sound it has no
                    // file for (hundreds of lines at each start): not said, unless asked for.
                    if line.contains("Missing sound for event") && !*SOUND_LINES {
                        continue;
                    }
                    // What its class archive leaves out, hundreds of lines as it ends.
                    if line.contains("][warning][cds") {
                        continue;
                    }
                    log(&format!("{prefix}{line}"));
                    // A thread of the mods' ended for want of memory: the rest goes on, without what it did. (Before
                    // it is connected, its start says how it went.)
                    if connected.load(Ordering::Relaxed) && line.contains("java.lang.OutOfMemoryError") {
                        report(&name, What::Struggles, Why::Memory);
                    }
                    if let Some(gives_up) = gives_up {
                        let mut gave = gave_up.lock().unwrap_or_else(|e| e.into_inner());
                        if why_line(&line) && gave.1.len() < 20 {
                            gave.1.push(line.clone());
                        }
                        if gives_up(&line) {
                            gave.0 = true;
                        }
                    }
                    tail.lock().unwrap_or_else(|e| e.into_inner()).push(line);
                }
            });
    }
    let fail = |process: &mut std::process::Child, why: String| -> String {
        let _ = process.kill();
        let status = process.wait().ok();
        // The output threads may still be reading the last lines.
        std::thread::sleep(Duration::from_millis(100));
        let lines = tail.lock().unwrap_or_else(|e| e.into_inner()).lines();
        let status = status.map(|s| format!(" ({s})")).unwrap_or_default();
        format!("{why}{status}; its last lines:\n{}", lines.join("\n"))
    };
    let started = Instant::now();
    let (reader, writer) = loop {
        match listener.accept(config.read_timeout) {
            Ok(Some(stream)) => break stream,
            Ok(None) => {}
            Err(e) => return Err(fail(&mut process, format!("accept: {e}"))),
        }
        if let Ok(Some(_)) = process.try_wait() {
            return Err(fail(
                &mut process,
                format!("{} exited before connecting", config.name),
            ));
        }
        let gave = gave_up.lock().unwrap_or_else(|e| e.into_inner()).clone();
        if gave.0 {
            let why = if gave.1.is_empty() {
                String::new()
            } else {
                format!(": {}", gave.1.join("\n"))
            };
            return Err(fail(
                &mut process,
                format!("{} failed to load its mods{why}", config.name),
            ));
        }
        if started.elapsed() > config.connect_timeout {
            return Err(fail(
                &mut process,
                format!("{} didn't connect", config.name),
            ));
        }
        std::thread::sleep(Duration::from_millis(5));
    };
    drop(listener);
    let mut peer = Peer::new(reader, writer);
    let hello = match peer.read_hello() {
        Ok(values) => values,
        Err(e) => return Err(fail(&mut process, format!("hello: {e}"))),
    };
    let text = |i: usize| {
        hello
            .get(i)
            .and_then(Value::as_str)
            .unwrap_or("")
            .to_string()
    };
    if hello.first().and_then(Value::as_i32) != Some(PROTOCOL) {
        return Err(fail(
            &mut process,
            format!("protocol {:?}, expected {PROTOCOL}", hello.first()),
        ));
    }
    if text(1) != token {
        return Err(fail(&mut process, "a connection without the token".into()));
    }
    let hello = Hello {
        runtime: text(2),
        java_version: text(3),
        pid: hello.get(4).and_then(Value::as_i64).unwrap_or(0),
    };
    // The runtime's arguments go in the welcome, not on the command line: Java decodes its
    // command line in the system's locale, which garbles paths like /home/Ivér under a C locale.
    let welcome = [
        Value::I32(PROTOCOL),
        Value::Strs(config.runtime_args.clone()),
    ];
    if let Err(e) = peer.welcome(&welcome) {
        return Err(fail(&mut process, format!("welcome: {e}")));
    }
    connected.store(true, Ordering::Relaxed);
    let process = Arc::new(Mutex::new(process));
    let stopping = Arc::new(AtomicBool::new(false));
    watch_end(&config.name, process.clone(), stopping.clone(), tail.clone());
    Ok(Child {
        peer,
        hello,
        process,
        stopping,
        tail,
    })
}

fn report(name: &str, what: What, why: Why) {
    trouble::report(name, what, why);
}

/// Finds out when the process ends though nobody told it to, and reports why ([`trouble`]).
fn watch_end(
    name: &str,
    process: Arc<Mutex<std::process::Child>>,
    stopping: Arc<AtomicBool>,
    tail: Arc<Mutex<Tail>>,
) {
    let name = name.to_owned();
    let _ = std::thread::Builder::new().name(format!("{name} watch")).spawn(move || {
        loop {
            std::thread::sleep(Duration::from_millis(500));
            if stopping.load(Ordering::Acquire) {
                return;
            }
            let status = match process.lock().unwrap_or_else(|e| e.into_inner()).try_wait() {
                Ok(None) => continue,
                Ok(Some(status)) => status,
                Err(_) => return,
            };
            // `stop` may have been what ended it.
            if stopping.load(Ordering::Acquire) {
                return;
            }
            // The output threads may still be reading the last lines.
            std::thread::sleep(Duration::from_millis(100));
            let lines = tail.lock().unwrap_or_else(|e| e.into_inner()).lines();
            report(&name, What::Ended, trouble::why(&lines.join("\n"), Some(status)));
            return;
        }
    });
}

impl Child {
    /// A call into the child (see [`Peer::call`]).
    pub fn call(
        &mut self,
        method: &str,
        args: &[Value],
        handler: &mut dyn Handler,
    ) -> Result<Vec<Value>, Error> {
        self.peer.call(method, args, handler)
    }

    /// The child's last output lines (for an error message).
    pub fn last_lines(&self) -> Vec<String> {
        self.tail.lock().unwrap_or_else(|e| e.into_inner()).lines()
    }

    /// The process's id (another for each runtime started).
    pub fn id(&self) -> u32 {
        self.process().id()
    }

    /// Whether the process still runs.
    pub fn running(&mut self) -> bool {
        matches!(self.process().try_wait(), Ok(None))
    }

    /// Says goodbye and waits up to `grace` for the process to end, then kills it.
    pub fn stop(&mut self, grace: Duration) -> Option<std::process::ExitStatus> {
        self.stopping.store(true, Ordering::Release);
        let _ = self.peer.bye();
        let until = Instant::now() + grace;
        while Instant::now() < until {
            if let Ok(Some(status)) = self.process().try_wait() {
                return Some(status);
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        let mut process = self.process();
        let _ = process.kill();
        process.wait().ok()
    }

    fn process(&self) -> std::sync::MutexGuard<'_, std::process::Child> {
        self.process.lock().unwrap_or_else(|e| e.into_inner())
    }
}

impl Drop for Child {
    fn drop(&mut self) {
        if self.running() {
            self.stop(Duration::from_secs(2));
        }
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn a_crash_says_why() {
        assert!(super::why_line("Description: Initializing game"));
        assert!(super::why_line(
            "java.lang.IllegalStateException: Failed to initialize GLFW"
        ));
        assert!(super::why_line(
            "[21:25:09] [Render thread/FATAL] [ne.ne.fm.ModLoader/CORE]: Mod jei requires mezz_config"
        ));
        assert!(!super::why_line(
            "[21:25:09] [Render thread/FATAL] [x/]: Crash report saved to /tmp/c.txt"
        ));
        assert!(!super::why_line(
            "\tat java.base/java.lang.Thread.run(Thread.java:1583)"
        ));
        assert!(!super::why_line(
            "[21:13:34] [Render thread/INFO] [minecraft/TextureAtlas]: Created: 1024x512x4"
        ));
    }

    #[test]
    fn tokens_are_long_and_differ() {
        let (a, b) = (super::token(), super::token());
        assert_eq!(a.len(), 32);
        assert_ne!(a, b);
    }
}

/// HORIZON_JAVA_SOUND_LOG=1: the child's missing-sound lines are logged too.
static SOUND_LINES: std::sync::LazyLock<bool> =
    std::sync::LazyLock::new(|| std::env::var("HORIZON_JAVA_SOUND_LOG").is_ok_and(|v| v == "1"));

/// The garbage collector a runtime runs with: one whose pauses stay short (ZGC's: around a millisecond, whatever the
/// heap's size). Horizon's game waits on each call to a runtime, so a stop-the-world pause there (G1, the default,
/// aims at 200 ms) is a lag spike in the game. Left out when the runtime's own options name a collector already, and
/// `HORIZON_RUNTIME_GC` names another (`g1`, `parallel`, `serial`) or `default` for the JVM's own choice.
fn pause_options(given: &[String]) -> Vec<String> {
    if given.iter().any(|a| a.starts_with("-XX:+Use") && a.ends_with("GC")) {
        return Vec::new();
    }
    let mut wanted = std::env::var("HORIZON_RUNTIME_GC").unwrap_or_default().to_ascii_lowercase();
    // On a machine of under 64 GB, G1 that gives memory back (R3): ZGC needs headroom on top of what the mods use to
    // keep its pauses short, and no compressed pointers (every reference 8 bytes, not 4), and several runtimes' of that
    // is what such a machine hasn't (four runtimes and the game took 9 GB with ZGC). LOTR's runtime among its people:
    // 1.7 GB with G1, 2.5 GB with ZGC, a turn's call no longer (p99 9.8 ms either way), and less of a core.
    if wanted.is_empty() && machine_megabytes().is_some_and(|mb| mb < 62 * 1024) {
        wanted = "g1".into();
    }
    let mut options: Vec<String> = match wanted.as_str() {
        "default" => Vec::new(),
        // G1 giving its free heap back to the system: the least memory, longer pauses.
        "g1" => vec![
            "-XX:+UseG1GC".into(),
            "-XX:MaxGCPauseMillis=15".into(),
            "-XX:MinHeapFreeRatio=10".into(),
            "-XX:MaxHeapFreeRatio=30".into(),
            "-XX:G1PeriodicGCInterval=30000".into(),
        ],
        "parallel" => vec!["-XX:+UseParallelGC".into()],
        "serial" => vec!["-XX:+UseSerialGC".into()],
        // The heap given back when idle (several runtimes on one machine), and kept near half the most it may have:
        // ZGC collects sooner rather than growing to its limit (it still may, when the mods need it).
        _ => {
            let mut z = vec!["-XX:+UseZGC".into(), "-XX:ZUncommitDelay=30".into()];
            if let Some(soft) = given.iter().rev().find_map(|a| a.strip_prefix("-Xmx")).and_then(half_of) {
                z.push(format!("-XX:SoftMaxHeapSize={soft}"));
            }
            z
        }
    };
    // Smaller objects (JDK 25's compact headers: 8 bytes less an object, a tenth or more of a heap of game objects),
    // and strings kept once. An older JVM that has not the option goes on without it.
    if std::env::var("HORIZON_RUNTIME_COMPACT").as_deref() != Ok("0") {
        options.extend(
            ["-XX:+IgnoreUnrecognizedVMOptions", "-XX:+UnlockExperimentalVMOptions", "-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication"]
                .map(String::from),
        );
    }
    options
}

/// A heap size as `-Xmx` writes it, in MB (`3G` → 3072).
pub(crate) fn megabytes(size: &str) -> Option<u64> {
    let (number, unit) = size.split_at(size.find(|c: char| !c.is_ascii_digit()).unwrap_or(size.len()));
    let n = number.parse::<u64>().ok()?;
    Some(match unit.to_ascii_lowercase().as_str() {
        "g" => n * 1024,
        "m" => n,
        "k" => n / 1024,
        "" => n >> 20,
        _ => return None,
    })
}

/// The machine's memory in MB (`/proc/meminfo`), when known.
pub(crate) fn machine_megabytes() -> Option<u64> {
    let text = std::fs::read_to_string("/proc/meminfo").ok()?;
    let line = text.lines().find(|l| l.starts_with("MemTotal:"))?;
    let kb: u64 = line.split_whitespace().nth(1)?.parse().ok()?;
    Some(kb / 1024)
}

/// Each runtime sized for its share of the machine (R5): the processors it believes it has (its GC workers, JIT
/// threads, mods' pools and the common pool all follow from it) a half of the machine's, 2 to 4. Several runtimes,
/// each sized for the whole machine, fought over its cores and kept threads and GC data for nothing.
/// `HORIZON_RUNTIME_CPUS=n` sets it; `0` leaves it out.
fn share_options(given: &[String]) -> Vec<String> {
    if given.iter().any(|a| a.starts_with("-XX:ActiveProcessorCount")) {
        return Vec::new();
    }
    let cpus = match std::env::var("HORIZON_RUNTIME_CPUS").ok().and_then(|v| v.parse::<usize>().ok()) {
        Some(0) => return Vec::new(),
        Some(n) => n,
        None => {
            let all = std::thread::available_parallelism().map_or(4, |n| n.get());
            (all / 2).clamp(2, 4)
        }
    };
    vec![format!("-XX:ActiveProcessorCount={cpus}")]
}

/// The native memory a runtime freed, given back to the system twice a minute: glibc keeps it (what loading textures and
/// models left, their OpenGL driver's), a quarter of a GB for LOTR's. Linux with glibc only; a JVM that has not the
/// option goes on without it. `HORIZON_RUNTIME_TRIM=0` leaves it out.
fn trim_options(given: &[String]) -> Vec<String> {
    if !cfg!(all(target_os = "linux", target_env = "gnu"))
        || std::env::var("HORIZON_RUNTIME_TRIM").as_deref() == Ok("0")
        || given.iter().any(|a| a.starts_with("-XX:TrimNativeHeapInterval"))
    {
        return Vec::new();
    }
    vec!["-XX:+IgnoreUnrecognizedVMOptions".into(), "-XX:TrimNativeHeapInterval=30000".into()]
}

/// How long a mod's web lookup waits when it sets no limit itself. Java waits for ever, and mods do it on the game's
/// thread: three lists of supporters read as a player joined stood the game still for 20 seconds on a slow answer.
fn network_options(given: &[String]) -> Vec<String> {
    [("sun.net.client.defaultConnectTimeout", 2000), ("sun.net.client.defaultReadTimeout", 3000)]
        .iter()
        .filter(|(name, _)| !given.iter().any(|a| a.starts_with(&format!("-D{name}="))))
        .map(|(name, ms)| format!("-D{name}={ms}"))
        .collect()
}

/// When the machine runs out of memory, the kernel ends a runtime before the game (R9): the bridge says the runtime
/// is gone, rather than the whole game vanishing. Linux only; raising one's own score needs no rights.
fn out_of_memory_first(pid: u32) {
    #[cfg(target_os = "linux")]
    {
        let score = std::env::var("HORIZON_RUNTIME_OOM_SCORE").unwrap_or_else(|_| "500".into());
        let _ = std::fs::write(format!("/proc/{pid}/oom_score_adj"), score);
    }
    #[cfg(not(target_os = "linux"))]
    let _ = pid;
}

/// The runtime's compiler and collector threads give way to the game when there is not a core for all: several runtimes
/// start beside the game, each compiling for a minute or two, and the game's own threads waited behind them (a turn of
/// its tick took 30 to 100 ms now and then, wherever it was). Their servers' and clients' threads keep their place.
/// Linux only (`renice`, which lowers a thread of one's own without rights).
fn yield_background(pid: u32) {
    if !cfg!(target_os = "linux") || std::env::var("HORIZON_RUNTIME_NICE").as_deref() == Ok("0") {
        return;
    }
    const BACKGROUND: [&str; 8] = ["C1 Compiler", "C2 Compiler", "GC Thread", "G1 ", "ZWorker", "ZDriver", "ZDirector", "StringDedup"];
    let _ = std::thread::Builder::new().name("runtime priorities".into()).spawn(move || {
        let mut done = std::collections::HashSet::new();
        // New ones come as it starts up and as it finds more to compile.
        for wait in [2, 5, 10, 20, 40, 60, 120, 300] {
            std::thread::sleep(Duration::from_secs(wait));
            let Ok(tasks) = std::fs::read_dir(format!("/proc/{pid}/task")) else {
                return;
            };
            let found: Vec<String> = tasks
                .flatten()
                .filter(|t| std::fs::read_to_string(t.path().join("comm")).is_ok_and(|n| BACKGROUND.iter().any(|b| n.starts_with(b))))
                .map(|t| t.file_name().to_string_lossy().into_owned())
                .filter(|t| done.insert(t.clone()))
                .collect();
            if !found.is_empty() {
                let _ = std::process::Command::new("renice")
                    .args(["-n", "8", "-p"])
                    .args(&found)
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .status();
            }
        }
    });
}

/// `HORIZON_MEM=1`: the runtime's resident and proportional memory (`/proc/<pid>/smaps_rollup`, PSS counting shared
/// pages, the class archives, once among those sharing them) logged every 30 s, beside its own `[horizon-mem]` lines
/// about its heap (R1). Ends with the process.
fn watch_resident(pid: u32, name: &str, log: &Log) {
    if std::env::var("HORIZON_MEM").as_deref() != Ok("1") {
        return;
    }
    let (name, log) = (name.to_owned(), log.clone());
    let _ = std::thread::Builder::new()
        .name(format!("{name} memory"))
        .spawn(move || {
            loop {
                std::thread::sleep(Duration::from_secs(30));
                let Ok(text) = std::fs::read_to_string(format!("/proc/{pid}/smaps_rollup")) else {
                    return;
                };
                let field = |key: &str| {
                    text.lines()
                        .find(|l| l.starts_with(key))
                        .and_then(|l| l.split_whitespace().nth(1))
                        .and_then(|kb| kb.parse::<u64>().ok())
                        .map_or(0, |kb| kb / 1024)
                };
                log(&format!(
                    "[{name}] memory: RSS {} MB, PSS {} MB, swapped {} MB",
                    field("Rss:"),
                    field("Pss:"),
                    field("Swap:")
                ));
            }
        });
}

/// Half of a heap size as `-Xmx` writes it (`3G` → `1536M`).
fn half_of(size: &str) -> Option<String> {
    let (number, unit) = size.split_at(size.find(|c: char| !c.is_ascii_digit())?);
    let mb = number.parse::<u64>().ok()?
        * match unit.to_ascii_lowercase().as_str() {
            "g" => 1024,
            "m" => 1,
            _ => return None,
        };
    Some(format!("{}M", mb / 2))
}

/// The runtime's classes as a shared archive (`-XX:+AutoCreateSharedArchive`, JDK 19+), written at its first clean
/// exit and mapped from the file after: the classes' data read-only and shared with the page cache, not built again
/// in each run's memory, and a faster start. Named by the JVM and class path, so other mods (another archive) never
/// meet a stale one. `HORIZON_RUNTIME_CDS=0` leaves it out.
fn class_data_options(config: &Config) -> Vec<String> {
    use std::hash::{Hash, Hasher};
    if std::env::var("HORIZON_RUNTIME_CDS").as_deref() == Ok("0")
        || config.jvm_args.iter().any(|a| a.starts_with("-XX:SharedArchiveFile") || a.starts_with("-Xshare"))
        // A system class loader of its own (1.7.10's RetroFuturaBootstrap): the JVM archives none of the classes it
        // loads, so the archive would only be dumped again at every exit for nothing.
        || config.jvm_args.iter().any(|a| a.starts_with("-Djava.system.class.loader"))
    {
        return Vec::new();
    }
    let mut h = std::collections::hash_map::DefaultHasher::new();
    config.java.hash(&mut h);
    config.class_path.hash(&mut h);
    let archive = config.dir.join(format!("{}-{:016x}.jsa", config.name, h.finish()));
    vec![
        "-XX:+IgnoreUnrecognizedVMOptions".into(),
        "-XX:+AutoCreateSharedArchive".into(),
        format!("-XX:SharedArchiveFile={}", archive.display()),
        // A missing or unusable archive is no reason not to start.
        "-Xshare:auto".into(),
    ]
}

