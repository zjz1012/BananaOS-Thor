// banana-linksave: LinkSave (WebDAV save sync, luguiyi/LinkSave's CLI) over the card's saves. On BananaOS's image
// LinkSave was a Ports add-on run by a shell script (extras/linksave/sync.sh); here the same steps are done by this
// helper, which the menu starts (Settings > Network > LinkSave) and which runs the linksave binary once per game:
//   banana-linksave [sync|upload|download]
//     sync      both ways (newer side wins; changed on both since the last sync: a conflict, exit 2)
//     upload    as sync, conflicts resolved with the card's save (uploaded)
//     download  as sync, conflicts resolved with the server's copy (downloaded); looks at every game too, so a save
//               the server has and the card doesn't yet comes down
//   banana-linksave seturl <url>     the WebDAV address written with `linksave config set --url` (Settings > LinkSave)
//   banana-linksave setuser <name>   its user name (`config set --user`; empty: none)
// The WebDAV password isn't in config.toml: the menu keeps it in banana/accounts.conf (linksave_password) and this
// helper hands it to each run as LINKSAVE_WEBDAV_PASSWORD (the variable LinkSave reads instead of its config's field).
// The card's saves are the normalised ones (save_norm.cpp): saves/<game>.srm, saves/gba/<game>.srm,
// saves/nds/<game>.sav; the ROMs are roms/<system>/...; LinkSave's own data (Config/config.toml, Logs, cache) is
// linksave/ beside them, as the add-on kept it on the card. Profiles are linksave's (flat, gba, nds) from
// <profiles dir>/<name>.json.
// Progress in /run/banana/linksave.status, one line: "running <done> <total> <game>", then
// "done <synced> <conflicts> <errors> <detail>", "unconfigured <detail>" or "error <detail>"; the same as
// linksave/last-result.txt ("status=..." and "detail=...").
#include <algorithm>
#include <cctype>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <set>
#include <sstream>
#include <string>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

namespace
{
	std::string envOr(const char* k, const std::string& def) { const char* v = getenv(k); return v && *v ? v : def; }
	const std::string RUN = envOr("BANANA_RUN", "/run/banana");
	const std::string ROMS = envOr("BANANA_ROMS", "/data/roms");
	const std::string BIN = envOr("BANANA_LINKSAVE_BIN", "/usr/bin/linksave");
	const std::string PROFILES = envOr("BANANA_LINKSAVE_PROFILES", "/usr/share/banana/linksave");

	std::string rootDir()
	{
		std::string r = ROMS;
		while (r.size() > 1 && r.back() == '/') r.pop_back();
		size_t sl = r.rfind('/');
		return sl == std::string::npos || sl == 0 ? "/" : r.substr(0, sl);
	}
	const std::string ROOT = rootDir();		// the card: roms/, saves/, linksave/
	const std::string APPDIR = ROOT + "/linksave";

	std::string lower(std::string s)
	{
		for (auto& c : s) c = (char)std::tolower((unsigned char)c);
		return s;
	}
	std::string trim(const std::string& s)
	{
		size_t a = s.find_first_not_of(" \t\r\n"), b = s.find_last_not_of(" \t\r\n");
		return a == std::string::npos ? "" : s.substr(a, b - a + 1);
	}
	bool exists(const std::string& p) { return access(p.c_str(), F_OK) == 0; }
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
	// whole file, or ""
	std::string slurp(const std::string& p)
	{
		std::ifstream f(p, std::ios::binary);
		if (!f) return "";
		std::ostringstream b;
		b << f.rdbuf();
		return b.str();
	}

	void writeFile(const std::string& p, const std::string& s, bool append = false)
	{
		FILE* f = fopen(p.c_str(), append ? "ab" : "wb");
		if (!f) return;
		fwrite(s.data(), 1, s.size(), f);
		fclose(f);
	}

	// the state line of the run, and last-result.txt beside the config
	void report(const std::string& line, const std::string& status, const std::string& detail)
	{
		mkdirs(RUN);
		const std::string tmp = RUN + "/linksave.status.tmp", dst = RUN + "/linksave.status";
		if (FILE* f = fopen(tmp.c_str(), "wb")) { std::string l = line + "\n"; fwrite(l.data(), 1, l.size(), f); fclose(f); rename(tmp.c_str(), dst.c_str()); }
		mkdirs(APPDIR);
		writeFile(APPDIR + "/last-result.txt", "status=" + status + "\ndetail=" + detail + "\n");
	}

	// a value in a key = value file (banana/accounts.conf, linksave's config.toml): the last line wins, quotes off
	std::string confVal(const std::string& path, const std::string& key)
	{
		std::ifstream f(path);
		std::string ln, r;
		while (std::getline(f, ln))
		{
			size_t a = ln.find_first_not_of(" \t\r");
			if (a == std::string::npos || ln[a] == '#') continue;
			size_t eq = ln.find('=', a);
			if (eq == std::string::npos || trim(ln.substr(a, eq - a)) != key) continue;
			std::string v = trim(ln.substr(eq + 1));
			if (v.size() >= 2 && v[0] == '"')
			{
				std::string s;
				for (size_t i = 1; i < v.size(); i++)
				{
					if (v[i] == '\\' && i + 1 < v.size()) { s += v[++i]; continue; }
					if (v[i] == '"') break;
					s += v[i];
				}
				v = s;
			}
			else if (v.size() >= 2 && v[0] == '\'' && v.back() == '\'') v = v.substr(1, v.size() - 2);
			r = v;
		}
		return r;
	}

	// the WebDAV password (banana/accounts.conf), handed to the runs as LINKSAVE_WEBDAV_PASSWORD: not in config.toml
	std::string gPass;
	std::string accountsFile() { return envOr("BANANA_DATA", ROOT + "/banana") + "/accounts.conf"; }

	// replace a quoted key's line in config.toml (the first one: the template's / the active [[storage]]'s); for an
	// empty user name, which `linksave config set --user` refuses (it wants a value); written whole then renamed
	bool setQuoted(const std::string& path, const std::string& key, const std::string& value)
	{
		const std::string text = slurp(path);
		if (text.empty()) return false;
		std::ostringstream out;
		bool done = false;
		std::istringstream in(text);
		std::string ln;
		while (std::getline(in, ln))
		{
			const std::string t = trim(ln);
			if (!done && t.compare(0, key.size(), key) == 0)
			{
				size_t p = t.find_first_not_of(" \t", key.size());
				if (p != std::string::npos && t[p] == '=')
				{
					std::string q = "\"";
					for (char c : value) { if (c == '"' || c == '\\') q += '\\'; q += c; }
					q += "\"";
					out << key << " = " << q << "\n";
					done = true;
					continue;
				}
			}
			out << ln << "\n";
		}
		if (!done) return false;
		const std::string tmp = path + ".tmp";
		FILE* f = fopen(tmp.c_str(), "wb");
		const std::string s = out.str();
		const bool ok = f && fwrite(s.data(), 1, s.size(), f) == s.size() && fclose(f) == 0 && rename(tmp.c_str(), path.c_str()) == 0;
		if (!ok) { if (f) unlink(tmp.c_str()); }
		return ok;
	}

	bool hasWebdav(const std::string& cfg)
	{
		// a url = "http..." (or https) line: what the add-on's script asked of config.toml too; the template's
		// placeholder (nas.example.com) isn't one yet
		std::istringstream in(slurp(cfg));
		std::string ln;
		while (std::getline(in, ln))
		{
			size_t h = ln.find('#');
			if (h != std::string::npos) ln = ln.substr(0, h);
			ln = trim(ln);
			if (ln.compare(0, 3, "url") != 0) continue;
			size_t eq = ln.find('=');
			if (eq == std::string::npos) continue;
			std::string v = trim(ln.substr(eq + 1));
			if (!v.empty() && (v[0] == '"' || v[0] == '\'')) v = v.substr(1);
			if ((v.compare(0, 7, "http://") == 0 || v.compare(0, 8, "https://") == 0) && v.find("nas.example.com") == std::string::npos) return true;
		}
		return false;
	}

	// one run of the linksave binary: stdout to outPath (unless empty), stderr appended to log; its exit status
	int runBin(const std::vector<std::string>& args, const std::string& outPath, const std::string& logPath)
	{
		pid_t p = fork();
		if (p < 0) return -1;
		if (p == 0)
		{
			int in = open("/dev/null", O_RDONLY);
			if (in >= 0) { dup2(in, 0); if (in > 2) close(in); }
			int out = open(outPath.empty() ? "/dev/null" : outPath.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
			if (out >= 0) { dup2(out, 1); if (out > 2) close(out); }
			int err = open(logPath.empty() ? "/dev/null" : logPath.c_str(), O_WRONLY | O_CREAT | O_APPEND, 0644);
			if (err >= 0) { dup2(err, 2); if (err > 2) close(err); }
			if (!gPass.empty()) setenv("LINKSAVE_WEBDAV_PASSWORD", gPass.c_str(), 1);
			std::vector<char*> av;
			for (auto& s : args) av.push_back(const_cast<char*>(s.c_str()));
			av.push_back(nullptr);
			execv(av[0], av.data());
			_exit(127);
		}
		int st = 0;
		while (waitpid(p, &st, 0) < 0) if (errno != EINTR) return -1;
		return WIFEXITED(st) ? WEXITSTATUS(st) : 128 + WTERMSIG(st);
	}

	// every file under dir whose extension (lower case) is in exts, sorted
	void walk(const std::string& dir, const std::set<std::string>& exts, std::vector<std::string>& out)
	{
		DIR* d = opendir(dir.c_str());
		if (!d) return;
		std::vector<std::string> names;
		while (dirent* e = readdir(d))
		{
			std::string n = e->d_name;
			if (n == "." || n == "..") continue;
			names.push_back(n);
		}
		closedir(d);
		std::sort(names.begin(), names.end());
		for (auto& n : names)
		{
			std::string p = dir + "/" + n;
			struct stat st;
			if (stat(p.c_str(), &st) != 0) continue;
			if (S_ISDIR(st.st_mode)) { walk(p, exts, out); continue; }
			if (!S_ISREG(st.st_mode) || n[0] == '.') continue;
			size_t dot = n.rfind('.');
			if (dot == std::string::npos) continue;
			if (exts.count(lower(n.substr(dot + 1)))) out.push_back(p);
		}
	}

	struct Job { std::string plat, profile, rom, game, sav; };

	void addJobs(const std::string& plat, const std::string& profile, const std::set<std::string>& exts, bool allRoms, std::vector<Job>& jobs)
	{
		std::vector<std::string> files;
		walk(ROMS + "/" + plat, exts, files);
		for (auto& rom : files)
		{
			std::string base = rom.substr(rom.rfind('/') + 1);
			std::string game = base.substr(0, base.rfind('.'));
			std::string sav;
			if (plat == "gba") sav = ROOT + "/saves/gba/" + game + ".srm";
			else if (plat == "nds") sav = ROOT + "/saves/nds/" + game + ".sav";
			else sav = ROOT + "/saves/" + game + ".srm";
			if (!allRoms && !exists(sav)) continue;
			jobs.push_back({ plat, profile, rom, game, sav });
		}
	}

	std::string quote(const std::string& s)
	{
		std::string r;
		for (char c : s)
		{
			if (c == '\n' || c == '\r' || c == '\t') r += ' ';
			else r += c;
		}
		return r;
	}
}

int main(int argc, char** argv)
{
	const std::string mode = argc > 1 ? argv[1] : "sync";
	const bool configMode = mode == "seturl" || mode == "setuser";

	if (access(BIN.c_str(), X_OK) != 0)
	{
		if (configMode) { printf("The linksave program isn't installed.\n"); return 1; }
		report("error linksave program missing", "error", "The linksave program isn't installed.");
		return 1;
	}
	mkdirs(APPDIR);
	mkdirs(APPDIR + "/Config");
	mkdirs(APPDIR + "/Logs");
	mkdirs(RUN);
	const std::string cfg = APPDIR + "/Config/config.toml", log = APPDIR + "/Logs/sync.log";

	// the menu's WebDAV settings (Settings > LinkSave): the config's url and user name, through LinkSave's own
	// `config set` (the template written first when there is none yet). The address and name go back on stdout as a
	// word when they couldn't be saved.
	if (configMode)
	{
		const std::string v = argc > 2 ? trim(argv[2]) : "";
		if (mode == "seturl")
		{
			if (v.compare(0, 7, "http://") != 0 && v.compare(0, 8, "https://") != 0) { printf("The address must start with http:// or https://.\n"); return 3; }
			for (char c : v) if ((unsigned char)c < 0x20 || c == ' ') { printf("The address can't have spaces.\n"); return 3; }
		}
		else
		{
			for (char c : v) if ((unsigned char)c < 0x20) { printf("The name can't have control characters.\n"); return 3; }
		}
		const std::string oldUrl = confVal(cfg, "url");
		if (!exists(cfg)) runBin({ BIN, "config", "init", "--root", ROOT, "--data-dir", APPDIR }, "", log);
		if (mode == "setuser" && v.empty())
		{
			if (!setQuoted(cfg, "username", "")) { printf("The name couldn't be saved.\n"); return 3; }
			return 0;
		}
		const int rc = runBin({ BIN, "config", "set", "--root", ROOT, "--data-dir", APPDIR, mode == "seturl" ? "--url" : "--user", v, "--json" }, "", log);
		if (rc != 0)
		{
			printf(mode == "seturl" ? "The address couldn't be saved.\n" : "The name couldn't be saved.\n");
			return 3;
		}
		// the template's user name (rg34xx) goes when the first real address is given: an anonymous server's starts empty
		if (mode == "seturl" && (oldUrl.empty() || oldUrl.find("nas.example.com") != std::string::npos) && confVal(cfg, "username") == "rg34xx")
			setQuoted(cfg, "username", "");
		return 0;
	}

	const std::string resolve = mode == "upload" ? "upload" : mode == "download" ? "download" : "";
	const bool allRoms = mode == "download";

	// one run at a time (the menu's rows can be pressed again while one works)
	const std::string lockPath = RUN + "/linksave.lock";
	int lockFd = open(lockPath.c_str(), O_CREAT | O_RDWR, 0644);
	if (lockFd < 0 || flock(lockFd, LOCK_EX | LOCK_NB) != 0) return 0;	// (another run is on)

	gPass = confVal(accountsFile(), "linksave_password");
	writeFile(log, "\n--- " + std::string(std::to_string((long long)time(nullptr))) + " " + mode + " ---\n", true);
	report("running 0 0 starting", "running", "Starting");	// (the first line at once: before the config is checked)

	// the config first (the template when there is none yet), then whether it has a WebDAV address
	if (!exists(cfg))
	{
		runBin({ BIN, "config", "init", "--root", ROOT, "--data-dir", APPDIR }, "", log);
	}
	if (!hasWebdav(cfg))
	{
		report("unconfigured set the WebDAV address in linksave/Config/config.toml", "unconfigured", "No WebDAV address set.");
		close(lockFd);
		return 3;
	}

	// the games: the systems the profiles cover (the add-on's list)
	std::vector<Job> jobs;
	auto ex = [&](std::initializer_list<const char*> l) { std::set<std::string> s; for (auto x : l) s.insert(x); return s; };
	{
		struct { const char* plat; const char* profile; std::set<std::string> exts; } groups[] = {
			{ "gba", "gba.json", ex({ "gba", "zip", "7z" }) },
			{ "nds", "nds.json", ex({ "nds", "zip", "7z" }) },
			{ "gb", "flat.json", ex({ "gb", "gbc", "zip", "7z" }) },
			{ "gbc", "flat.json", ex({ "gbc", "gb", "zip", "7z" }) },
			{ "nes", "flat.json", ex({ "nes", "zip", "7z" }) },
			{ "snes", "flat.json", ex({ "sfc", "smc", "zip", "7z" }) },
			{ "megadrive", "flat.json", ex({ "md", "gen", "zip", "7z" }) },
			{ "c64", "flat.json", ex({ "d64", "t64", "prg", "zip", "7z" }) },
			{ "zxspectrum", "flat.json", ex({ "tap", "tzx", "z80", "zip", "7z" }) },
			{ "psx", "flat.json", ex({ "chd", "pbp", "cue", "zip", "7z" }) },
			{ "n64", "flat.json", ex({ "z64", "n64", "v64", "zip", "7z" }) },
			{ "gameandwatch", "flat.json", ex({ "mgw", "zip", "7z" }) },
			{ "pico-8", "flat.json", ex({ "p8", "png", "zip" }) },
		};
		for (auto& g : groups)
		{
			if (!exists(PROFILES + "/" + g.profile)) continue;
			if (access((ROMS + "/" + g.plat).c_str(), F_OK) != 0) continue;
			addJobs(g.plat, g.profile, g.exts, allRoms, jobs);
		}
	}
	std::sort(jobs.begin(), jobs.end(), [](const Job& a, const Job& b) { return a.rom < b.rom; });

	if (jobs.empty())
	{
		report("done 0 0 0 nothing to sync yet", "ok", "No saves to sync yet.");
		close(lockFd);
		return 0;
	}

	int synced = 0, conflicts = 0, errors = 0;
	std::string lastErr;
	const std::string lastJson = APPDIR + "/last.json";
	for (size_t i = 0; i < jobs.size(); i++)
	{
		const Job& j = jobs[i];
		report("running " + std::to_string(i) + " " + std::to_string(jobs.size()) + " " + quote(j.game), "running", "Syncing " + j.game);
		std::vector<std::string> a = { BIN, "sync", "--root", ROOT, "--data-dir", APPDIR, "--profile", PROFILES + "/" + j.profile,
			"--platform", j.plat, "--game", j.game, "--rom", j.rom, "--only", "sav" };
		if (!resolve.empty()) { a.push_back("--resolve"); a.push_back(resolve); }
		a.push_back("--json");
		const int code = runBin(a, lastJson, log);
		if (code == 0) synced++;
		else if (code == 2) conflicts++;
		else { errors++; lastErr = "linksave exit " + std::to_string(code) + " (" + j.game + ")"; }
	}

	std::string detail;
	if (conflicts > 0)
	{
		detail = std::to_string(conflicts) + (conflicts == 1 ? " save changed on both sides" : " saves changed on both sides") +
			": Sync now stops at the conflict; Upload keeps the card's copy, Download the server's.";
		report("done " + std::to_string(synced) + " " + std::to_string(conflicts) + " " + std::to_string(errors) + " " + detail, "conflict", detail);
		close(lockFd);
		return 2;
	}
	if (errors > 0)
	{
		detail = std::to_string(errors) + (errors == 1 ? " save didn't sync" : " saves didn't sync") + " (" + (lastErr.empty() ? "see linksave/Logs/sync.log" : lastErr) + ")";
		report("done " + std::to_string(synced) + " " + std::to_string(conflicts) + " " + std::to_string(errors) + " " + detail, "error", detail);
		close(lockFd);
		return 1;
	}
	detail = synced == 0 ? "No saves to sync yet." : std::to_string(synced) + (synced == 1 ? " save synced." : " saves synced.");
	report("done " + std::to_string(synced) + " 0 0 " + detail, "ok", detail);
	close(lockFd);
	return 0;
}
