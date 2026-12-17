// Save folders on the card brought in step with saves/ states/ (save_norm.h).
#include "save_norm.h"
#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <map>
#include <set>
#include <sys/stat.h>
#include <unistd.h>

namespace banana
{
	namespace savenorm
	{
		namespace
		{
			struct Info
			{
				bool ok = false;
				long long size = 0;
				long long mtime = 0;	// nanoseconds
				long long sec = 0;
				long nsec = 0;
			};
			Info finfo(const std::string& p)
			{
				struct stat st;
				if (stat(p.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) return {};
				Info i;
				i.ok = true;
				i.size = (long long)st.st_size;
				i.sec = (long long)st.st_mtim.tv_sec;
				i.nsec = st.st_mtim.tv_nsec;
				i.mtime = i.sec * 1000000000LL + i.nsec;
				return i;
			}
			bool isDir(const std::string& p) { struct stat st; return stat(p.c_str(), &st) == 0 && S_ISDIR(st.st_mode); }
			std::vector<std::string> listDir(const std::string& dir)
			{
				std::vector<std::string> v;
				DIR* d = opendir(dir.c_str());
				if (!d) return v;
				while (dirent* e = readdir(d))
				{
					std::string n = e->d_name;
					if (n == "." || n == "..") continue;
					v.push_back(n);
				}
				closedir(d);
				std::sort(v.begin(), v.end());
				return v;
			}
			std::string baseOf(const std::string& p) { size_t s = p.rfind('/'); return s == std::string::npos ? p : p.substr(s + 1); }
			std::string dirOf(const std::string& p) { size_t s = p.rfind('/'); return s == std::string::npos || s == 0 ? "/" : p.substr(0, s); }
			std::string lower(std::string s) { for (char& c : s) if (c >= 'A' && c <= 'Z') c += 'a' - 'A'; return s; }
			bool endsWith(const std::string& s, const std::string& x) { return s.size() >= x.size() && s.compare(s.size() - x.size(), x.size(), x) == 0; }
			// "foo.srm" -> "foo"; "foo.state1" -> "foo"; "foo" -> "foo"
			std::string stemOf(const std::string& name)
			{
				size_t d = name.rfind('.');
				return d == std::string::npos || d == 0 ? name : name.substr(0, d);
			}
			// a file a save sync could carry (never backups, part files, dot files, quick-resume states)
			bool skipName(const std::string& n)
			{
				if (n.empty() || n[0] == '.') return true;
				for (const char* x : { ".tmp", ".part", ".new", ".bak" }) if (endsWith(n, x)) return true;
				if (n.find(".resume.") != std::string::npos || n.find(".savenorm.") != std::string::npos) return true;
				return false;
			}
			bool mkdirs(const std::string& dir)
			{
				if (dir.empty() || dir == "/") return true;
				if (isDir(dir)) return true;
				size_t s = dir.rfind('/');
				if (s != std::string::npos && s > 0 && !mkdirs(dir.substr(0, s))) return false;
				if (mkdir(dir.c_str(), 0755) == 0 || errno == EEXIST) return true;
				return isDir(dir);
			}
			bool readAll(const std::string& p, std::string& out)
			{
				out.clear();
				FILE* f = fopen(p.c_str(), "rb");
				if (!f) return false;
				char buf[65536];
				for (size_t n; (n = fread(buf, 1, sizeof buf, f)) > 0;) out.append(buf, n);
				bool ok = !ferror(f);
				fclose(f);
				return ok;
			}
			// Some Android 16 builds' FUSE answers a stat() of a file an app just renamed over with the old file's
			// mtime (the inode is new, adb shell sees the time we set, the app keeps reading the old one). So the
			// file is written in place and its time set on the open descriptor with futimens: no rename, and what
			// the app reads back is what it wrote.
			bool writeAll(const std::string& p, const char* data, size_t n, const Info* mtime)
			{
				if (!mkdirs(dirOf(p))) return false;
				int fd = open(p.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
				if (fd < 0) return false;
				size_t off = 0;
				bool ok = true;
				while (off < n)
				{
					ssize_t w = write(fd, data + off, n - off);
					if (w <= 0) { if (errno == EINTR) continue; ok = false; break; }
					off += (size_t)w;
				}
				if (ok && mtime)
				{
					struct timespec ts[2];
					ts[0].tv_sec = mtime->sec; ts[0].tv_nsec = mtime->nsec;
					ts[1].tv_sec = mtime->sec; ts[1].tv_nsec = mtime->nsec;
					if (futimens(fd, ts) != 0) ok = false;
				}
				if (ok && fsync(fd) != 0) ok = false;
				close(fd);
				return ok;
			}
			// the copy being overwritten kept under banana/save-backup (never synced: not under saves/ or states/)
			void keepOld(const std::string& root, const std::string& dst, const Info& di)
			{
				if (!di.ok) return;
				std::string dir = root + "/banana/save-backup";
				if (!mkdirs(dir)) return;
				std::string bp = dir + "/" + baseOf(dst) + "." + std::to_string(di.sec);
				if (access(bp.c_str(), F_OK) == 0) return;
				std::string data;
				if (readAll(dst, data)) writeAll(bp, data.data(), data.size(), &di);
			}
			// copy src over dst when src is the newer one; both copies keep the newer file's time, so a second run
			// does nothing (the source of truth is whoever wrote last, not which folder this is)
			bool newerTo(const std::string& root, const std::string& src, const std::string& dst, Stats& st, bool count)
			{
				Info si = finfo(src), di = finfo(dst);
				if (!si.ok) return false;
				if (di.ok && si.mtime <= di.mtime) return false;
				std::string data;
				if (!readAll(src, data)) return false;
				if (di.ok && di.size == si.size)
				{
					std::string cur;
					if (readAll(dst, cur) && cur == data) return false;	// (same bytes: nothing to do)
				}
				if (di.ok) keepOld(root, dst, di);
				if (!writeAll(dst, data.data(), data.size(), &si)) return false;
				if (count) st.ingested++;
				return true;
			}
			void walkFiles(const std::string& dir, const std::string& rel, int depth, std::vector<std::string>& out)
			{
				if (!isDir(dir) || depth < 0) return;
				for (const auto& n : listDir(dir))
				{
					if (skipName(n)) continue;
					std::string p = dir + "/" + n, r = rel.empty() ? n : rel + "/" + n;
					if (isDir(p)) { if (depth > 0) walkFiles(p, r, depth - 1, out); }
					else if (finfo(p).ok) out.push_back(r);
				}
			}
			int countFiles(const std::string& dir, int depth, const char* ext = nullptr)
			{
				std::vector<std::string> files;
				walkFiles(dir, "", depth, files);
				int n = 0;
				for (const auto& f : files)
					if (!ext || endsWith(lower(f), ext)) n++;
				return n;
			}

			// ---- RetroArch: core folders flattened, like saves-flat on the image ---------------------------------
			bool systemDir(const std::string& root, const std::string& name)
			{
				if (name == "nds" || name == "psp" || name == "cdata") return false;
				return isDir(root + "/roms/" + name);
			}
			std::string coreDirForSystem(const std::string& sys)
			{
				static const std::map<std::string, std::string> m = {
					{ "nes", "FCEUmm" }, { "snes", "Snes9x" }, { "gb", "Gambatte" }, { "gbc", "Gambatte" }, { "gba", "mGBA" },
					{ "n64", "Mupen64Plus-Next" }, { "psx", "SwanStation" }, { "pce", "Beetle PCE Fast" },
					{ "virtualboy", "Beetle VB" }, { "pokemini", "PokeMini" }, { "mastersystem", "Genesis Plus GX" },
					{ "segacd", "Genesis Plus GX" }, { "gamegear", "Genesis Plus GX" }, { "megadrive", "PicoDrive" },
					{ "sega32x", "PicoDrive" }, { "saturn", "YabaSanshiro" },
				};
				auto it = m.find(sys);
				return it == m.end() ? "" : it->second;
			}
			// the system folder of a game, by the ROM on the card with that name
			std::string systemOfGame(const std::string& root, const std::string& stem)
			{
				std::string roms = root + "/roms";
				for (const auto& sys : listDir(roms))
				{
					if (sys[0] == '.' || sys == "nds" || sys == "psp") continue;
					std::string dir = roms + "/" + sys;
					if (!isDir(dir)) continue;
					for (const auto& f : listDir(dir))
					{
						if (f[0] == '.' || lower(baseOf(f)) == ".sav") continue;
						if (stemOf(f) == stem) return sys;
					}
				}
				return "";
			}
			// the RetroArch folder a save belongs in: the core folder already holding that name, else the one its
			// system's core uses, else flat ("" flat)
			// GBA saves live in saves/gba/ (BananaOS 0.8's run-retroarch points every GBA core there); the GBA cores
			// RetroArch names as folders are mGBA, gpSP and the older VBA cores
			bool isGbaCore(const std::string& name)
			{
				static const std::set<std::string> cores = { "mGBA", "gpSP", "VBA Next", "VBA-M", "Beetle GBA", "vba_next" };
				return cores.count(name) > 0;
			}
			// where a save under RetroArch/saves (rel: its name, or its core/system folder and name) belongs under
			// saves/: GBA games' saves in saves/gba/<name> as BananaOS keeps them, everything else as it is
			std::string saveRel(const std::string& root, const std::string& rel, const std::string& name)
			{
				size_t s = rel.find('/');
				if (s != std::string::npos)
				{
					std::string top = rel.substr(0, s);
					if (top == "gba" || isGbaCore(top)) return "gba/" + name;
					if (systemDir(root, top)) return rel;
				}
				std::string sys = systemOfGame(root, stemOf(name));
				if (sys == "gba") return "gba/" + name;
				return rel;
			}
			void raTargets(const std::string& root, const std::string& rel, const std::string& name, std::set<std::string>& targets)
			{
				std::string ra = root + "/RetroArch/saves";
				// a core folder that already has a file of this name
				for (const auto& d : listDir(ra))
				{
					if (d[0] == '.') continue;
					std::string dd = ra + "/" + d;
					if (!isDir(dd) || systemDir(root, d)) continue;
					if (finfo(dd + "/" + name).ok) targets.insert(dd + "/" + name);
				}
				std::string sys;
				size_t s = rel.find('/');
				if (s != std::string::npos && systemDir(root, rel.substr(0, s))) sys = rel.substr(0, s);
				else
				{
					sys = systemOfGame(root, stemOf(name));
				}
				if (sys == "gba")
				{
					// (every GBA core the phone may run: mGBA, gpSP; also the gba system folder some setups use)
					targets.insert(ra + "/mGBA/" + name);
					targets.insert(ra + "/gpSP/" + name);
					targets.insert(ra + "/gba/" + name);
				}
				std::string core = coreDirForSystem(sys);
				if (!core.empty()) targets.insert(ra + "/" + core + "/" + name);
				targets.insert(ra + "/" + name);	// (flat too: RetroArch with core sorting off reads it there)
			}
			void raSaves(const std::string& root, Stats& st)
			{
				std::string ra = root + "/RetroArch/saves";
				if (!isDir(ra)) return;
				std::string saves = root + "/saves";
				// a flat saves/<name> of a GBA game (an earlier Android run's flattening): moved into saves/gba/
				if (isDir(saves))
				{
					for (const auto& n : listDir(saves))
					{
						std::string p = saves + "/" + n;
						if (isDir(p) || skipName(n)) continue;
						if (systemOfGame(root, stemOf(n)) != "gba") continue;
						std::string dst = saves + "/gba/" + n;
						newerTo(root, p, dst, st, true);
						// (the flat copy goes once the canonical one holds the newest: keeping both would sync one game twice)
						Info di = finfo(dst);
						if (di.ok) unlink(p.c_str());
					}
				}
				// ingest: every file in RetroArch/saves, a core folder's flattened (a system folder like gba kept)
				std::vector<std::pair<std::string, std::string>> srcs;	// source -> relative under saves/
				for (const auto& n : listDir(ra))
				{
					if (skipName(n)) continue;
					std::string p = ra + "/" + n;
					if (finfo(p).ok) { srcs.push_back({ p, saveRel(root, n, n) }); continue; }
					if (!isDir(p) || n == "cdata") continue;
					bool sys = systemDir(root, n) || n == "gba";
					for (const auto& f : listDir(p))
					{
						if (skipName(f)) continue;
						std::string fp = p + "/" + f;
						if (!finfo(fp).ok) continue;
						srcs.push_back({ fp, saveRel(root, (sys ? n + "/" : "") + f, f) });
					}
				}
				for (const auto& s : srcs) newerTo(root, s.first, saves + "/" + s.second, st, true);
				// distribute: canonical saves (not the DS/PSP ones) to RetroArch's folders
				std::vector<std::string> rels;
				walkFiles(saves, "", 1, rels);
				for (const auto& rel : rels)
				{
					if (rel.compare(0, 4, "nds/") == 0 || rel.compare(0, 4, "psp/") == 0) continue;
					std::string name = baseOf(rel);
					if (endsWith(lower(name), ".dsv")) continue;
					// (a flat GBA save that couldn't be moved yet: its canonical copy is what is distributed)
					if (rel.find('/') == std::string::npos && systemOfGame(root, stemOf(name)) == "gba") continue;
					std::string canon = saves + "/" + rel;
					Info ci = finfo(canon);
					if (!ci.ok) continue;
					std::set<std::string> targets;
					raTargets(root, rel, name, targets);
					for (const auto& t : targets)
					{
						Info ti = finfo(t);
						if (ti.ok && ci.mtime <= ti.mtime) continue;
						std::string data;
						if (!readAll(canon, data)) continue;
						if (ti.ok && ti.size == ci.size)
						{
							std::string cur;
							if (readAll(t, cur) && cur == data) continue;
						}
						if (ti.ok) keepOld(root, t, ti);
						if (writeAll(t, data.data(), data.size(), &ci)) st.distributed++;
					}
				}
			}
			void raStates(const std::string& root, Stats& st)
			{
				std::string ra = root + "/RetroArch/states";
				if (!isDir(ra)) return;
				std::vector<std::pair<std::string, std::string>> srcs;
				for (const auto& n : listDir(ra))
				{
					if (skipName(n)) continue;
					std::string p = ra + "/" + n;
					if (finfo(p).ok) { srcs.push_back({ p, n }); continue; }
					if (!isDir(p)) continue;
					for (const auto& f : listDir(p))
					{
						if (skipName(f)) continue;
						std::string fp = p + "/" + f;
						if (finfo(fp).ok) srcs.push_back({ fp, f });
					}
				}
				for (const auto& s : srcs) newerTo(root, s.first, root + "/states/" + s.second, st, true);
				std::string states = root + "/states";
				std::vector<std::string> rels;
				walkFiles(states, "", 1, rels);
				for (const auto& rel : rels)
				{
					if (rel.compare(0, 4, "psp/") == 0) continue;
					std::string name = baseOf(rel), canon = states + "/" + rel;
					Info ci = finfo(canon);
					if (!ci.ok) continue;
					std::set<std::string> targets;
					// (core folder a state of that name sits in, its system's core, or flat)
					for (const auto& d : listDir(ra))
					{
						if (d[0] == '.') continue;
						std::string dd = ra + "/" + d;
						if (isDir(dd) && finfo(dd + "/" + name).ok) targets.insert(dd + "/" + name);
					}
					std::string sys = systemOfGame(root, stemOf(name));
					std::string core = coreDirForSystem(sys);
					if (!core.empty()) targets.insert(ra + "/" + core + "/" + name);
					targets.insert(ra + "/" + name);
					for (const auto& t : targets)
					{
						Info ti = finfo(t);
						if (ti.ok && ci.mtime <= ti.mtime) continue;
						std::string data;
						if (!readAll(canon, data)) continue;
						if (ti.ok && ti.size == ci.size)
						{
							std::string cur;
							if (readAll(t, cur) && cur == data) continue;
						}
						if (ti.ok) keepOld(root, t, ti);
						if (writeAll(t, data.data(), data.size(), &ci)) st.distributed++;
					}
				}
			}

			// ---- Nintendo DS: DraStic's .dsv and melonDS's .sav share one raw save -----------------------------
			bool validSaveSize(long long n) { return n >= 512 && n <= 8388608 && (n & (n - 1)) == 0; }
			// DeSmuME's footer (DraStic's .dsv): raw save + 122 bytes (or 40 of an older DraStic); raw as it is without
			bool rawOfDsv(const std::string& dsv, std::string& raw, long long& rawSize)
			{
				raw.clear(); rawSize = 0;
				if (!readAll(dsv, raw)) return false;
				long long n = (long long)raw.size();
				if (n > 40 && n >= 16 && raw.compare(raw.size() - 16, 16, "|-DESMUME SAVE-|") == 0)
				{
					uint32_t ver, padded;
					memcpy(&ver, raw.data() + n - 20, 4);
					memcpy(&padded, raw.data() + n - 36, 4);
					if (ver == 0 && ((long long)padded == n - 122 || (long long)padded == n - 40)) rawSize = (long long)padded;
					else return false;
				}
				else rawSize = n;
				if (!validSaveSize(rawSize)) return false;
				raw.resize((size_t)rawSize);
				return true;
			}
			bool romExists(const std::string& romDir, const std::string& stem)
			{
				for (const auto& f : listDir(romDir))
				{
					if (f[0] == '.' || stemOf(f) != stem) continue;
					std::string l = lower(f);
					if (endsWith(l, ".sav") || endsWith(l, ".dsv")) continue;
					if (finfo(romDir + "/" + f).ok) return true;
				}
				return false;
			}
			void ndsSaves(const std::string& root, Stats& st)
			{
				std::string drastic = root + "/DraStic/backup", mel = root + "/roms/nds", canon = root + "/saves/nds";
				std::set<std::string> names;
				for (const auto& n : listDir(drastic))
					if (!skipName(n) && endsWith(lower(n), ".dsv")) names.insert(n.substr(0, n.size() - 4));
				for (const auto& n : listDir(mel))
					if (!skipName(n) && endsWith(lower(n), ".sav")) names.insert(n.substr(0, n.size() - 4));
				for (const auto& n : listDir(canon))
					if (!skipName(n) && endsWith(lower(n), ".sav")) names.insert(n.substr(0, n.size() - 4));
				for (const auto& g : names)
				{
					struct Cand { std::string src; std::string raw; Info info; bool usable = false; };
					std::vector<Cand> cs;
					{
						std::string p = drastic + "/" + g + ".dsv";
						Info i = finfo(p);
						if (i.ok)
						{
							Cand c; c.src = p; c.info = i;
							long long sz = 0;
							if (rawOfDsv(p, c.raw, sz)) { c.usable = true; i.size = sz; c.info.size = sz; cs.push_back(c); }
						}
					}
					{
						std::string p = mel + "/" + g + ".sav";
						Info i = finfo(p);
						if (i.ok && validSaveSize(i.size))
						{
							Cand c; c.src = p; c.info = i;
							if (readAll(p, c.raw)) { c.usable = true; cs.push_back(c); }
						}
					}
					{
						std::string p = canon + "/" + g + ".sav";
						Info i = finfo(p);
						if (i.ok && validSaveSize(i.size))
						{
							Cand c; c.src = p; c.info = i;
							if (readAll(p, c.raw)) { c.usable = true; cs.push_back(c); }
						}
					}
					if (cs.empty()) continue;
					// the newest usable copy wins (same size classes only: 512 bytes up to 8 MiB, a power of two)
					size_t win = 0;
					for (size_t i = 1; i < cs.size(); i++) if (cs[i].info.mtime > cs[win].info.mtime) win = i;
					const Cand& w = cs[win];
					std::string cp = canon + "/" + g + ".sav";
					Info ci = finfo(cp);
					if (w.src != cp && (!ci.ok || ci.mtime < w.info.mtime || ci.size != w.info.size))
					{
						// canonical is behind: write the newest raw save there (unless it already holds it)
						std::string cur;
						const bool same = ci.ok && ci.size == (long long)w.raw.size() && readAll(cp, cur) && cur == w.raw;
						if (!same)
						{
							if (ci.ok) keepOld(root, cp, ci);
							if (writeAll(cp, w.raw.data(), w.raw.size(), &w.info)) st.ingested++;
						}
					}
					// distribute: DraStic (raw bytes; it reads a raw .dsv) and melonDS beside its ROM
					auto put = [&](const std::string& dst, bool onlyIfPresent)
					{
						Info di = finfo(dst);
						if (onlyIfPresent && !di.ok) return;
						if (di.ok && di.mtime >= w.info.mtime) return;
						// (DraStic's own .dsv with a footer has the same time as its raw save: leave it as it is)
						if (di.ok)
						{
							std::string cur;
							if (di.size == (long long)w.raw.size() && readAll(dst, cur) && cur == w.raw) return;
							keepOld(root, dst, di);
						}
						if (writeAll(dst, w.raw.data(), w.raw.size(), &w.info)) st.distributed++;
					};
					put(drastic + "/" + g + ".dsv", !romExists(mel, g));
					if (romExists(mel, g)) put(mel + "/" + g + ".sav", false);
				}
			}
			// ---- PPSSPP: the card's PSP folder mirrored both ways ------------------------------------------------
			void mirrorTree(const std::string& root, const std::string& pub, const std::string& canon, int depth, Stats& st)
			{
				if (!isDir(pub) && !isDir(canon)) return;
				std::vector<std::string> rels;
				walkFiles(pub, "", depth, rels);
				for (const auto& rel : rels) newerTo(root, pub + "/" + rel, canon + "/" + rel, st, true);
				rels.clear();
				walkFiles(canon, "", depth, rels);
				for (const auto& rel : rels) newerTo(root, canon + "/" + rel, pub + "/" + rel, st, false) && st.distributed++;
			}
		}

		Stats normalize(const std::string& root, bool states)
		{
			Stats st;
			if (root.empty()) return st;
			raSaves(root, st);
			ndsSaves(root, st);
			// (the public PSP folder is the memstick once PPSSPP's Memory Stick folder was set to it, as its guide says)
			mirrorTree(root, root + "/PSP/SAVEDATA", root + "/saves/psp/SAVEDATA", 3, st);
			if (states)
			{
				raStates(root, st);
				mirrorTree(root, root + "/PSP/PPSSPP_STATE", root + "/states/psp/PPSSPP_STATE", 1, st);
			}
			return st;
		}

		std::vector<Emu> status(const std::string& root)
		{
			std::vector<Emu> v;
			{
				Emu e; e.id = "retroarch"; e.state = State::Ready;
				std::vector<std::string> rels;
				walkFiles(root + "/saves", "", 1, rels);
				for (const auto& r : rels)
					if (r.compare(0, 4, "nds/") != 0 && r.compare(0, 4, "psp/") != 0 && !endsWith(lower(r), ".dsv")) e.saves++;
				v.push_back(e);
			}
			{
				Emu e; e.id = "nds-melonds";
				std::set<std::string> games;
				for (const auto& n : listDir(root + "/saves/nds"))
				{
					if (skipName(n) || !endsWith(lower(n), ".sav")) continue;
					Info fi = finfo(root + "/saves/nds/" + n);
					if (fi.ok && validSaveSize(fi.size)) games.insert(stemOf(n));
				}
				for (const auto& n : listDir(root + "/roms/nds"))
				{
					if (skipName(n) || !endsWith(lower(n), ".sav")) continue;
					Info fi = finfo(root + "/roms/nds/" + n);
					if (fi.ok && validSaveSize(fi.size)) games.insert(stemOf(n));
				}
				e.saves = (int)games.size();
				// ready with a save or a DS ROM (its default stores saves beside the ROMs); nothing there: not set up
				int roms = 0;
				for (const auto& n : listDir(root + "/roms/nds"))
					if (!skipName(n) && !endsWith(lower(n), ".sav") && !endsWith(lower(n), ".dsv") && finfo(root + "/roms/nds/" + n).ok) roms++;
				e.state = (e.saves > 0 || roms > 0) ? State::Ready : State::Setup;
				v.push_back(e);
			}
			{
				Emu e; e.id = "nds-drastic";
				e.saves = countFiles(root + "/DraStic/backup", 0, ".dsv");
				e.state = (e.saves > 0 || isDir(root + "/DraStic/backup")) ? State::Ready : State::Setup;
				v.push_back(e);
			}
			{
				// (a save folder a game makes in SAVEDATA; its files aren't counted one by one)
				Emu e; e.id = "ppsspp";
				for (const auto& n : listDir(root + "/PSP/SAVEDATA"))
					if (!skipName(n) && isDir(root + "/PSP/SAVEDATA/" + n)) e.saves++;
				e.state = e.saves > 0 ? State::Ready : State::Setup;
				v.push_back(e);
			}
			{ Emu e; e.id = "azahar"; e.state = State::Info; v.push_back(e); }
			{ Emu e; e.id = "ps2-aethersx2"; e.state = State::Unsupported; v.push_back(e); }
			{ Emu e; e.id = "ps1-duckstation"; e.state = State::Unsupported; v.push_back(e); }
			return v;
		}
	}
}
