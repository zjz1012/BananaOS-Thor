// banana-syncthing: Syncthing (the Go daemon, built for Android as libbanana_syncthing_bin.so) on the handheld, as a
// BananaOS add-on's shell scripts once ran it (extras/syncthing/start.sh, stop.sh, status.sh). The menu (Settings >
// Network > Syncthing) starts and stops it through this helper:
//   banana-syncthing start    the daemon in the background: its home (config.xml, keys, database, lock) is in the
//                             app's own storage (Syncthing lock()s its folder, and the card's FUSE storage answers
//                             flock with ENOSYS; the app's storage is ext4), the log <card>/syncthing/syncthing.log, the
//                             Web UI on http://<ip>:8384/, no browser, no automatic upgrades; prints "started <pid>"
//   banana-syncthing stop     SIGTERM to the pid in run/banana/syncthing.pid; if it is still there after 10 s,
//                             SIGKILL; the pid file goes when it does
//   banana-syncthing status   "running <pid>" or "stopped"
//   banana-syncthing id       the device ID from <home>/config.xml (empty before the first start)
// The binary's path is BANANA_SYNCTHING_BIN (the app's native library folder); run/banana is BANANA_RUN, the card
// is the folder above BANANA_ROMS (roms/), as the other helpers take it. The home is the app's files folder (the
// parent of BANANA_RUN's root/, <files>/root/run/banana on Android), syncthing/ there.
#include <cerrno>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fcntl.h>
#include <fstream>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

namespace
{
	std::string envOr(const char* k, const std::string& def) { const char* v = getenv(k); return v && *v ? v : def; }
	const std::string RUN = envOr("BANANA_RUN", "/run/banana");
	const std::string ROMS = envOr("BANANA_ROMS", "/data/roms");
	const std::string BIN = envOr("BANANA_SYNCTHING_BIN", "/usr/bin/syncthing");

	std::string rootDir()
	{
		std::string r = ROMS;
		while (r.size() > 1 && r.back() == '/') r.pop_back();
		size_t sl = r.rfind('/');
		return sl == std::string::npos || sl == 0 ? "/" : r.substr(0, sl);
	}
	// the app's own folder: BANANA_RUN is <files>/root/run/banana (the core's /run/banana); on the image (/run/banana,
	// no app folder) the home goes on the data partition beside roms/ instead
	std::string homeDir()
	{
		std::string r = RUN;
		while (r.size() > 1 && r.back() == '/') r.pop_back();
		auto ends = [](const std::string& s, const std::string& suf) { return s.size() >= suf.size() && s.compare(s.size() - suf.size(), suf.size(), suf) == 0; };
		if (ends(r, "/run/banana"))
		{
			r = r.substr(0, r.size() - 11);
			if (ends(r, "/root")) r = r.substr(0, r.size() - 5);
			if (!r.empty() && r != "/") return r + "/syncthing";
		}
		return rootDir() + "/syncthing/config";
	}
	const std::string ROOT = rootDir();				// the card: roms/, saves/, syncthing/ (the log), banana/
	const std::string HOME_DIR = homeDir();			// the app's storage: config.xml, cert.pem, key.pem, index-v2
	const std::string LOGDIR = ROOT + "/syncthing";	// the card: syncthing.log (the add-on's folder)
	const std::string LOG = LOGDIR + "/syncthing.log";
	const std::string TMP = HOME_DIR + "/tmp";
	const std::string PIDFILE = RUN + "/syncthing.pid";

	std::string trim(const std::string& s)
	{
		size_t a = s.find_first_not_of(" \t\r\n"), b = s.find_last_not_of(" \t\r\n");
		return a == std::string::npos ? "" : s.substr(a, b - a + 1);
	}
	void mkdirs(const std::string& p)
	{
		std::string cur;
		for (size_t i = 0; i < p.size(); i++)
		{
			cur += p[i];
			if (p[i] == '/' && cur.size() > 1) mkdir(cur.c_str(), 0755);
		}
		if (!cur.empty()) mkdir(cur.c_str(), 0755);
	}
	std::string slurp(const std::string& p)
	{
		std::ifstream f(p, std::ios::binary);
		if (!f) return "";
		std::ostringstream b;
		b << f.rdbuf();
		return b.str();
	}
	void writeFile(const std::string& p, const std::string& s)
	{
		const std::string tmp = p + ".tmp";
		FILE* f = fopen(tmp.c_str(), "wb");
		if (!f) return;
		const bool ok = fwrite(s.data(), 1, s.size(), f) == s.size() && fclose(f) == 0 && rename(tmp.c_str(), p.c_str()) == 0;
		if (!ok) unlink(tmp.c_str());
	}
	// the pid of the running daemon (0: none; a stale pid file is removed)
	pid_t readPid()
	{
		std::ifstream f(PIDFILE);
		int p = 0;
		f >> p;
		if (p <= 0) return 0;
		if (kill(p, 0) == 0) return (pid_t)p;
		unlink(PIDFILE.c_str());
		return 0;
	}
}

int main(int argc, char** argv)
{
	const std::string mode = argc > 1 ? argv[1] : "status";
	const pid_t cur = readPid();

	if (mode == "start")
	{
		if (cur > 0) { printf("running %d\n", (int)cur); return 0; }
		if (access(BIN.c_str(), X_OK) != 0) { printf("The Syncthing program isn't installed.\n"); return 1; }
		mkdirs(HOME_DIR);
		mkdirs(TMP);
		mkdirs(LOGDIR);
		mkdirs(RUN);
		pid_t p = fork();
		if (p < 0) { printf("Syncthing didn't start.\n"); return 1; }
		if (p == 0)
		{
			setsid();
			int nul = open("/dev/null", O_RDONLY);
			if (nul >= 0) { dup2(nul, 0); if (nul > 2) close(nul); }
			int lg = open(LOG.c_str(), O_WRONLY | O_CREAT | O_APPEND, 0644);
			if (lg >= 0) { dup2(lg, 1); dup2(lg, 2); if (lg > 2) close(lg); }
			// the add-on's start.sh, as flags: the daemon in the foreground of its own session, its home on the card,
			// the page on all the handheld's addresses, no browser (there is none), no self-upgrade
			setenv("STNOUPGRADE", "1", 1);
			setenv("TMPDIR", TMP.c_str(), 1);
			execl(BIN.c_str(), BIN.c_str(), "serve", ("--home=" + HOME_DIR).c_str(), "--gui-address=0.0.0.0:8384",
				"--no-browser", "--no-upgrade", (char*)nullptr);
			_exit(127);
		}
		writeFile(PIDFILE, std::to_string((int)p) + "\n");
		printf("started %d\n", (int)p);
		return 0;
	}
	if (mode == "stop")
	{
		if (cur <= 0) { unlink(PIDFILE.c_str()); printf("stopped\n"); return 0; }
		kill(cur, SIGTERM);
		// (up to 10 s for a clean shutdown; SIGKILL after that)
		for (int i = 0; i < 100 && kill(cur, 0) == 0; i++)
		{
			struct timespec ts { 0, 100 * 1000 * 1000 };
			nanosleep(&ts, nullptr);
		}
		if (kill(cur, 0) == 0) kill(cur, SIGKILL);
		unlink(PIDFILE.c_str());
		printf("stopped\n");
		return 0;
	}
	if (mode == "status")
	{
		if (cur > 0) printf("running %d\n", (int)cur); else printf("stopped\n");
		return 0;
	}
	if (mode == "id")
	{
		const std::string all = slurp(HOME_DIR + "/config.xml");
		size_t a = all.find("<device id=\"");
		if (a != std::string::npos)
		{
			a += 12;
			size_t b = all.find('"', a);
			printf("%s\n", trim(all.substr(a, b == std::string::npos ? b : b - a)).c_str());
		}
		return 0;
	}
	printf("usage: banana-syncthing start|stop|status|id\n");
	return 2;
}
