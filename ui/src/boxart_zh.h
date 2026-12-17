#pragma once
// Chinese ROM filename -> English canonical title lookup (boxart-zh.tsv).
// Table format: UTF-8, LF, tab-separated: <system>\t<normalized_zh_key>\t<english_title>
// Lines starting with '#' and blank lines are ignored.
#include <algorithm>
#include <cctype>
#include <fstream>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace banana::boxart_zh
{
	inline bool hasCjk(const std::string& s)
	{
		for (size_t i = 0; i + 2 < s.size(); i++)
		{
			unsigned char c0 = (unsigned char)s[i];
			unsigned char c1 = (unsigned char)s[i + 1];
			unsigned char c2 = (unsigned char)s[i + 2];
			if (c0 < 0xE3 || c0 > 0xE9) continue;
			if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80) continue;
			unsigned cp = ((c0 & 0x0Fu) << 12) | ((c1 & 0x3Fu) << 6) | (c2 & 0x3Fu);
			if ((cp >= 0x3400 && cp <= 0x4DBF) || (cp >= 0x4E00 && cp <= 0x9FFF)) return true;
		}
		return false;
	}

	inline std::string stripLeadingIndex(const std::string& s)
	{
		size_t i = 0;
		while (i < s.size() && (s[i] == ' ' || s[i] == '\t')) i++;
		size_t d = i;
		while (d < s.size() && std::isdigit((unsigned char)s[d])) d++;
		if (d > i && d - i <= 5)
		{
			size_t j = d;
			while (j < s.size() && (s[j] == ' ' || s[j] == '\t')) j++;
			if (j < s.size() && (s[j] == '-' || s[j] == '.' || s[j] == '_'))
			{
				j++;
				while (j < s.size() && (s[j] == ' ' || s[j] == '\t')) j++;
				return s.substr(j);
			}
			// UTF-8 en-dash / em-dash (E2 80 93 / E2 80 94) or full-width dot/dash
			if (j + 2 < s.size() && (unsigned char)s[j] == 0xE2 && (unsigned char)s[j + 1] == 0x80 &&
				((unsigned char)s[j + 2] == 0x93 || (unsigned char)s[j + 2] == 0x94))
			{
				j += 3;
				while (j < s.size() && (s[j] == ' ' || s[j] == '\t')) j++;
				return s.substr(j);
			}
			if (j > d) return s.substr(j);
		}
		return s;
	}

	inline std::string stripBrackets(const std::string& s)
	{
		std::string out;
		out.reserve(s.size());
		int depth = 0;
		for (size_t i = 0; i < s.size();)
		{
			unsigned char c = (unsigned char)s[i];
			if (c == '(' || c == '[' || c == '{') { depth++; i++; continue; }
			if (c == ')' || c == ']' || c == '}') { if (depth > 0) depth--; i++; continue; }
			if (i + 2 < s.size())
			{
				unsigned char c1 = (unsigned char)s[i + 1], c2 = (unsigned char)s[i + 2];
				// Full-width （ ） ［ ］
				if (c == 0xEF && c1 == 0xBC && (c2 == 0x88 || c2 == 0xBB)) { depth++; i += 3; continue; }
				if (c == 0xEF && c1 == 0xBC && (c2 == 0x89 || c2 == 0xBD)) { if (depth > 0) depth--; i += 3; continue; }
				// 【 】
				if (c == 0xE3 && c1 == 0x80 && c2 == 0x90) { depth++; i += 3; continue; }
				if (c == 0xE3 && c1 == 0x80 && c2 == 0x91) { if (depth > 0) depth--; i += 3; continue; }
			}
			if (depth == 0) out.push_back(s[i]);
			i++;
		}
		return out;
	}

	inline std::string normalizeKey(const std::string& s)
	{
		std::string out;
		out.reserve(s.size());
		for (size_t i = 0; i < s.size();)
		{
			unsigned char c = (unsigned char)s[i];
			if (c < 0x80)
			{
				if (std::isalnum(c)) out.push_back((char)std::tolower(c));
				i++;
				continue;
			}
			// Decode 2/3/4-byte UTF-8 to skip CJK/full-width punctuation & symbols
			size_t len = (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 1;
			if (i + len > s.size()) { i++; continue; }
			unsigned cp = 0;
			if (len == 2) cp = ((c & 0x1Fu) << 6) | ((unsigned char)s[i + 1] & 0x3Fu);
			else if (len == 3) cp = ((c & 0x0Fu) << 12) | (((unsigned char)s[i + 1] & 0x3Fu) << 6) | ((unsigned char)s[i + 2] & 0x3Fu);
			else if (len == 4) cp = ((c & 0x07u) << 18) | (((unsigned char)s[i + 1] & 0x3Fu) << 12) | (((unsigned char)s[i + 2] & 0x3Fu) << 6) | ((unsigned char)s[i + 3] & 0x3Fu);

			// Full-width ASCII alnum -> ASCII lower
			if (cp >= 0xFF10 && cp <= 0xFF19) { out.push_back((char)('0' + (cp - 0xFF10))); i += len; continue; }
			if (cp >= 0xFF21 && cp <= 0xFF3A) { out.push_back((char)('a' + (cp - 0xFF21))); i += len; continue; }
			if (cp >= 0xFF41 && cp <= 0xFF5A) { out.push_back((char)('a' + (cp - 0xFF41))); i += len; continue; }

			// Skip common punctuation ranges: Latin-1 punct, General Punctuation, CJK Symbols/Punct, Fullwidth Punct
			bool punct = (cp == 0x00B7) || (cp >= 0x2000 && cp <= 0x206F) ||
				(cp >= 0x3000 && cp <= 0x303F) || (cp == 0x30FB) ||
				(cp >= 0xFF00 && cp <= 0xFF0F) || (cp >= 0xFF1A && cp <= 0xFF20) ||
				(cp >= 0xFF3B && cp <= 0xFF40) || (cp >= 0xFF5B && cp <= 0xFF65);
			if (!punct) out.append(s, i, len);
			i += len;
		}
		return out;
	}

	inline std::string stripTrailingTags(std::string k)
	{
		static const char* const SUFFIXES[] = {
			"简体中文版", "繁体中文版", "繁體中文版", "完整汉化版", "完全汉化版", "完美汉化版",
			"最终汉化版", "最新汉化版", "个人汉化版", "测试汉化版", "简体汉化版", "繁体汉化版",
			"汉化修正版", "汉化最终版", "汉化完美版", "汉化测试版", "汉化正式版", "汉化预览版",
			"免通信进化版", "免通讯进化版", "免通信进化", "免通讯进化", "防黑屏版",
			"简体中文", "繁体中文", "繁體中文", "完整汉化", "完全汉化", "完美汉化", "最终汉化",
			"简中版", "繁中版", "中文版", "汉化版", "漢化版", "修正版", "完美版", "最终版",
			"完全版", "正式版", "测试版", "公测版", "预览版", "体验版", "去码版", "配音版",
			"语音版", "大字体版", "大体字版", "无敌版", "修改版", "金手指版", "改版",
			"简中", "繁中", "简体", "繁体", "繁體", "汉化", "漢化", "中文"
		};
		bool changed = true;
		while (changed)
		{
			changed = false;
			// Strip trailing version like v10, v12, v2, ver11
			size_t p = k.size();
			while (p > 0 && std::isdigit((unsigned char)k[p - 1])) p--;
			if (p < k.size() && p > 0 && k[p - 1] == 'v')
			{
				// Only strip if preceded by non-ASCII (e.g. 中文名v1.2)
				if (p >= 2 && (unsigned char)k[p - 2] >= 0x80)
				{
					k.erase(p - 1);
					changed = true;
					continue;
				}
			}
			for (const char* suf : SUFFIXES)
			{
				size_t sl = std::char_traits<char>::length(suf);
				if (k.size() > sl && k.compare(k.size() - sl, sl, suf) == 0)
				{
					k.erase(k.size() - sl);
					changed = true;
					break;
				}
			}
		}
		return k;
	}

		// Roman numerals as Chinese ROM names write them (勇者斗恶龙IV) against the table's digits (勇者斗恶龙4), and the
		// other way round. Only right after a CJK character, so an English word keeps its i and v ("mario").
		inline bool asciiLetter(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'); }
		inline std::string romanToArabic(const std::string& k)
		{
			static const std::pair<const char*, char> R[] = {
				{ "viii", '8' }, { "vii", '7' }, { "iii", '3' }, { "vi", '6' }, { "iv", '4' }, { "ix", '9' }, { "ii", '2' }, { "v", '5' }, { "i", '1' }
			};
			std::string out;
			out.reserve(k.size());
			bool changed = false;
			for (size_t i = 0; i < k.size();)
			{
				bool matched = false;
				if (i > 0 && (unsigned char)k[i - 1] >= 0x80)	// (the CJK character's last byte)
				{
					for (const auto& r : R)
					{
						size_t l = std::char_traits<char>::length(r.first);
						if (k.compare(i, l, r.first) == 0 && (i + l == k.size() || !asciiLetter(k[i + l])))
						{
							out.push_back(r.second);
							i += l;
							changed = matched = true;
							break;
						}
					}
				}
				if (!matched) out.push_back(k[i++]);
			}
			return changed ? out : "";
		}
		inline std::string arabicToRoman(const std::string& k)
		{
			static const std::pair<int, const char*> R[] = {
				{ 9, "ix" }, { 8, "viii" }, { 7, "vii" }, { 6, "vi" }, { 5, "v" }, { 4, "iv" }, { 3, "iii" }, { 2, "ii" }, { 1, "i" }
			};
			size_t d = k.size();
			while (d > 0 && k[d - 1] >= '0' && k[d - 1] <= '9') d--;
			if (d == k.size() || d == 0 || k.size() - d != 1 || (unsigned char)k[d - 1] < 0x80) return "";	// (one digit, after CJK)
			int n = k[d] - '0';
			for (const auto& r : R)
				if (r.first == n) return k.substr(0, d) + r.second;
			return "";
		}

	struct Table
	{
		// key: "<system>\t<zh_key>" -> "<english_title>"
		std::unordered_map<std::string, std::string> map;

		void loadFile(const std::string& path)
		{
			std::ifstream f(path);
			if (!f) return;
			std::string ln;
			while (std::getline(f, ln))
			{
				if (!ln.empty() && ln.back() == '\r') ln.pop_back();
				if (ln.empty() || ln[0] == '#') continue;
				size_t t1 = ln.find('\t');
				if (t1 == std::string::npos) continue;
				size_t t2 = ln.find('\t', t1 + 1);
				if (t2 == std::string::npos) continue;
				std::string sys = ln.substr(0, t1);
				std::string key = ln.substr(t1 + 1, t2 - t1 - 1);
				std::string en = ln.substr(t2 + 1);
				if (sys.empty() || key.empty() || en.empty()) continue;
				map[sys + "\t" + key] = std::move(en);
			}
		}

		void load(const std::vector<std::string>& paths)
		{
			for (const auto& p : paths) loadFile(p);
		}

		std::string lookupKey(const std::string& sys, const std::string& key) const
		{
			if (key.empty()) return "";
			auto it = map.find(sys + "\t" + key);
			if (it != map.end()) return it->second;
			it = map.find("*\t" + key);
			if (it != map.end()) return it->second;
			return "";
		}

		// keys the same name may go by: a numeral written the other way, and (NDS) a "ds" on the end or not:
		// 勇者斗恶龙IV / 勇者斗恶龙4, 马里奥赛车 / 马里奥赛车ds
		std::vector<std::string> variants(const std::string& sys, const std::string& k) const
		{
			std::vector<std::string> out;
			auto add = [&](const std::string& v) { if (!v.empty() && v != k) out.push_back(v); };
			add(romanToArabic(k));
			add(arabicToRoman(k));
			if (sys == "nds")
			{
				if (k.size() > 2 && k.compare(k.size() - 2, 2, "ds") == 0) add(k.substr(0, k.size() - 2));
				else add(k + "ds");
			}
			return out;
		}

		// Returns English canonical title if stem contains CJK and matches the table, else "".
		std::string resolve(const std::string& sys, const std::string& stem) const
		{
			if (map.empty() || !hasCjk(stem)) return "";
			std::string s = stripLeadingIndex(stem);

			// the exact key first, then the variants (a few steps, so 马里奥赛车IV reaches 马里奥赛车ds too)
			auto tryKey = [&](const std::string& base) -> std::string
			{
				if (std::string en = lookupKey(sys, base); !en.empty()) return en;
				std::vector<std::string> q{ base }, seen{ base };
				for (size_t qi = 0; qi < q.size() && seen.size() < 16; qi++)
					for (const auto& v : variants(sys, q[qi]))
					{
						if (std::find(seen.begin(), seen.end(), v) != seen.end()) continue;
						seen.push_back(v);
						if (std::string en = lookupKey(sys, v); !en.empty()) return en;
						q.push_back(v);
					}
				return "";
			};

			// Pass 1: strip bracketed tags like [CHS], (v1.2), (ACG汉化组)
			std::string k1 = stripTrailingTags(normalizeKey(stripBrackets(s)));
			if (std::string en = tryKey(k1); !en.empty()) return en;

			// Pass 2: keep bracketed text (e.g. 口袋妖怪(精灵宝可梦)白金)
			std::string k2 = stripTrailingTags(normalizeKey(s));
			if (k2 != k1)
				if (std::string en = tryKey(k2); !en.empty()) return en;

			return "";
		}
	};
}
