#pragma once
#include <cstdint>
#include <string>
#include <vector>
#include "json.h"

namespace banana
{
	// Themes made by users: a .json in /data/banana/themes (or one of the image's in /usr/share/banana/themes), picked
	// in Settings > Display & sound > Theme as "user:<file name without .json>". A theme starts from Banana's dark or
	// light palette ("base") and replaces any of its colours by name ("colors") and the accent ("accent"); see
	// /usr/share/banana/themes/README.txt.

	// a theme's .json: "user:<name>" from the card or the image, "file:<path>" any file (headless runs); else ""
	std::string themePath(const std::string& value);

	// a theme's document. A theme can extend another ("extends": "<its file name without .json>": beside it, else on
	// the card, else in the image): its members go over that one's, objects member by member (so one colour, one var
	// or one component can be replaced), anything else whole, and a null takes a member away. dirs: the folders the
	// theme's files are looked for in, its own first
	JPtr readThemeDoc(const std::string& path, std::string* why = nullptr, std::vector<std::string>* dirs = nullptr);
	std::vector<std::string> themeDirs(const std::string& path);

	struct UserTheme { std::string value, name; };	// "user:ocean", the theme's own name ("Ocean")
	std::vector<UserTheme> userThemes();				// the card's first, then the image's (a card file of the same name wins)

	// the Theme setting's value -> the palette it draws with ("dark", "light" or "carts"), with a user theme's colours
	// and accent set for it (rnds::themeColors, rnds::accent); any other theme clears them and sets accentName's accent.
	// A theme that can't be read falls back to dark, its reason in *why
	std::string applyTheme(const std::string& value, const std::string& accentName, std::string* why = nullptr);
	// a user theme ("user:<name>") that sets its own accent: Settings' Accent colour row has nothing to change then
	bool themeSetsAccent(const std::string& value);
	// the Accent colour row's choices in a theme: Banana's six (yellow, blue, red, green, purple, pink) under the
	// theme's names and in its colours ("accents": { "green": { "name": "Lime", "color": "#9be15d", "ink": "#0d1606" } }),
	// in the theme's order, and before them the theme's own ("accents": { "own": { ... } }: the setting's value "theme")
	struct ThemeAccent { std::string value, name; uint32_t color = 0; };	// color 0xRRGGBB
	std::vector<ThemeAccent> themeAccents(const std::string& value);
	// the accent a theme starts in: "theme" when it has its own, else ""
	std::string themeOwnAccent(const std::string& value);
	// a theme's own picture of itself ("preview": "<file>.png" beside its .json, the top panel's home at 640x480), else ""
	std::string themePreview(const std::string& value);
	// a system's icon: the theme's own for it (themeFiles.icons by system id), else def
	std::string themedIcon(const std::string& systemId, const std::string& def);

	// a theme's "settings": { "glass": 14, "pane": "#14161e6b", "edge": "#ffffff30" }: Settings' panels frosted glass
	// over the theme's pictures (glass.h), with that tint and hairline edge (ARGB), in Inter. blur 0: as before.
	// "frost": { "top": ..., "bottom": ... }: those pictures already blurred (no blur on the handheld then)
	// "round": the panels' corners that many times rounder; "shadow": a soft shadow under each panel in that colour
	// (ARGB) instead of the hairline edge; "pills": the companion's tabs and Back to game as pills (Plaza's)
	struct GlassLook
	{
		float blur = 0; uint32_t pane = 0x6b14161e, edge = 0x30ffffff; std::string frostTop, frostBottom;
		float round = 1; uint32_t shadow = 0; bool pills = false;
	};
	extern GlassLook glassLook;
}
