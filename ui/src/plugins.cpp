#include "plugins.h"
#include "settings.h"

namespace banana
{
	namespace plugins
	{
		const std::vector<Plugin>& all()
		{
#ifdef __ANDROID__
			static const std::vector<Plugin> v = {
				{ "homesync", "Home server sync", "Your games, box art and saves from a Romhost or RomM server at home. Off: the Home server pages are hidden and nothing syncs by itself." },
				{ "scrape", "Box art", "Covers, title screens, genres and years for your games, scraped from libretro and TwilightBoxart. Off: the Box art pages are hidden and nothing is fetched." },
				{ "linksave", "LinkSave", "Game saves synced both ways with a WebDAV folder on a computer, a NAS or Nextcloud. Off: the LinkSave page is hidden." },
				{ "syncthing", "Syncthing", "Game saves synced both ways with a computer or another handheld running Syncthing. Off: the Syncthing page is hidden and its daemon is stopped." },
				{ "fileserver", "File sharing", "The card on your network as web pages in a browser: browse, download and upload files. Off: the File sharing page is hidden and the server is stopped." },
			};
			return v;
#else
			static const std::vector<Plugin> v;
			return v;
#endif
		}

		std::string key(const std::string& id) { return "plugin." + id; }

		bool on(const std::string& data, const std::string& id)
		{
			return getConfValue(data + "/settings.conf", key(id), "on") != "off";
		}
	}
}
