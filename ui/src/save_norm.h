#pragma once
// Save folders on the card, as the Android emulators keep them, brought in step with the saves/ states/ layout the
// home server sync already knows (ui/src/sync.cpp; on BananaOS's image saves-flat and nds-saves do this job).
//
// Only public storage is touched: Android won't let the launcher into another app's Android/data. So:
//   RetroArch   RetroArch/saves/<core or file>, RetroArch/states/  ->  saves/<file> (flattened), states/<file>
//   melonDS     roms/nds/<game>.sav (saved beside the ROM) and saves/nds/<game>.sav (a save folder picked in
//               melonDS)  ->  saves/nds/<game>.sav (raw)
//   DraStic     DraStic/backup/<game>.dsv  ->  raw save in saves/nds/<game>.sav; the raw save is written back to
//               both DS emulators, so they share their saves (newest wins, old copies kept in banana/save-backup)
//   PPSSPP      PSP/SAVEDATA/** (once its Memory Stick folder is the card's PSP folder)  ->  saves/psp/SAVEDATA/**
//               and PSP/PPSSPP_STATE/**  ->  states/psp/PPSSPP_STATE/**
// AetherSX2 and DuckStation keep their memory cards in Android/data only: not reachable, reported as unsupported.
#include <string>
#include <vector>

namespace banana
{
	namespace savenorm
	{
		enum class State { Ready, Setup, Unsupported, Info };
		struct Emu
		{
			std::string id;		// "retroarch", "nds-melonds", "nds-drastic", "ppsspp", "azahar", "ps2-aethersx2", "ps1-duckstation"
			State state = State::Info;
			int saves = 0;
		};
		struct Stats { int ingested = 0, distributed = 0; };

		// the card's root (the folder above banana/) for a data folder such as /storage/emulated/0/banana
		inline std::string rootOfData(const std::string& data)
		{
			size_t s = data.rfind('/');
			return s == std::string::npos || s == 0 ? data : data.substr(0, s);
		}

		// root: the card's root (the folder above banana/; /storage/emulated/0 on the RG DDS)
		std::vector<Emu> status(const std::string& root);
		Stats normalize(const std::string& root, bool states);
	}
}
