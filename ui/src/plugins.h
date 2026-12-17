#pragma once
// Banana's optional features, as plugins: each one has a switch in Settings > System > Plugins and its own
// settings.conf key, plugin.<id> = on | off. No line (an older card) is on. A plugin that is off keeps its pages out
// of Settings and nothing it runs starts: banana-sync's automatic sync (main.cpp), Syncthing's daemon and the file
// server (Core.java, FileServer.java), the scraper (startScrape, the game page's Box art row and the first-time
// setup's Box art slide).
#include <string>
#include <vector>

namespace banana
{
	namespace plugins
	{
		struct Plugin
		{
			const char* id;		// settings.conf's plugin.<id>: the id the C++ and Java sides both check
			const char* name;	// the row's label
			const char* help;	// the row's help: what it does, and what off leaves out
		};
		// every plugin, in Settings' order (none on the Linux image: there they are the image's own parts)
		const std::vector<Plugin>& all();
		// a plugin's settings key ("plugin.<id>")
		std::string key(const std::string& id);
		// whether a plugin is on (settings.conf under data: plugin.<id> = off turns it off; anything else, or no
		// line, is on)
		bool on(const std::string& data, const std::string& id);
	}
}
