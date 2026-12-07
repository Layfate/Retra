# Retra extension repository

Catalog extensions for Retra (extension API 1). Add this URL in Retra under **Browse → Extensions → ⋮ → Extension repos → Add**:

```
https://raw.githubusercontent.com/Layfate/Retra/main/extensions/index.json
```

## Extensions

Each website is its own extension. Install the ones you want under **Browse → Extensions**; their GB, GBC and GBA sources then appear in **Sources**, where you can open and search them. Sites with Nintendo DS games also have a separate **DS** extension (for example *PokéHarbor DS*), which needs a Retra version with Nintendo DS support.

- **FE Universe**: GBA: 251 ROM hacks with cover art, plus website search and downloads into Library
- **GameBrew**: GBA: 81 ROM hacks with cover art, plus website search and downloads into Library
- **Hackdex**: GB, GBC, GBA: website source, searched and downloaded in Retra's in-app browser
- **Operation iDroid**: GBC, GBA: 109 ROM hacks with cover art, plus website search and downloads into Library
- **Operation iDroid DS**: NDS: 20 ROM hacks with cover art, plus website search and downloads into Library
- **PokéCoders**: GBC, GBA: 170 ROM hacks with cover art, plus website search and downloads into Library
- **PokéCoders DS**: NDS: 16 ROM hacks with cover art, plus website search and downloads into Library
- **PokéCommunity**: GB, GBC, GBA: website source, searched and downloaded in Retra's in-app browser
- **PokéHarbor**: GBC, GBA: 1,178 ROM hacks with cover art, plus website search and downloads into Library
- **PokéHarbor DS**: NDS: 102 ROM hacks with cover art, plus website search and downloads into Library
- **PokéMerald**: GBC, GBA: 169 ROM hacks with cover art, plus website search and downloads into Library
- **PokéMerald DS**: NDS: 27 ROM hacks with cover art, plus website search and downloads into Library
- **PokeMundo**: GBC, GBA: 151 ROM hacks with cover art, plus website search and downloads into Library
- **PokeMundo DS**: NDS: 30 ROM hacks with cover art, plus website search and downloads into Library
- **RHDI**: GB, GBC, GBA: website source, searched and downloaded in Retra's in-app browser
- **Romhacking.net**: GB, GBC, GBA: website source, searched and downloaded in Retra's in-app browser
- **Roms Games**: GB, GBC, GBA: official releases (No-Intro) with box art, 4,641 games; each opens a title search on the website
- **Roms Games DS**: NDS: official releases (No-Intro) with box art, 5,301 games; each opens a title search on the website

These extensions replace the former all-in-one Retra Sources extension. Retra removes Retra Sources after the repository refreshes; games you added to Library keep working, and pinned sources stay pinned once you install their website again.

## How the sources work

| Source | Platforms | In Retra |
|---|---|---|
| Roms Games | GB, GBC, GBA | Official releases (No-Intro) with box art; each game opens a Roms Games title search |
| PokéHarbor | GBC, GBA | Hack catalog from its public WordPress API, with artwork |
| PokeMundo | GBC, GBA | Hack catalog from its public WordPress API, with artwork |
| PokéCoders | GBC, GBA | Hack catalog from its public WordPress API, with artwork |
| PokéMerald | GBC, GBA | Hack catalog from its public WordPress API, with artwork |
| Operation iDroid | GBC, GBA | Hack catalog from its sitemap and page data, with artwork |
| PokéHarbor DS, PokeMundo DS, PokéCoders DS, PokéMerald DS, Operation iDroid DS | NDS | The same sites' Nintendo DS hack catalogs, as separate extensions |
| Roms Games DS | NDS | Official Nintendo DS releases (No-Intro) with box art; each game opens a Roms Games title search |
| GameBrew | GBA | GBA hacks and translations from its public wiki API, with author, version and artwork |
| FE Universe | GBA | Completed Fire Emblem hacks (FE6, FE7 and FE8 bases) from its public forum API, with artwork |
| Romhacking.net | GB, GBC, GBA | Website source: search and download in the in-app browser |
| Hackdex | GB, GBC, GBA | Website source: browse and download in the in-app browser |
| RHDI | GB, GBC, GBA | Website source: the Romhacking Database Initiative, browsed in the in-app browser |
| PokéCommunity | GB, GBC, GBA | Website source: its Completed ROM Hacks Showcase forum, browsed in the in-app browser |

Romhacking.net, Hackdex and PokéCommunity protect their pages with a bot check, and RHDI has no public listing, so the builder cannot list their games. Open them from the source page; Retra shows the site in its in-app browser, where you can pass the check, search and download.

Search the installed catalogs in Retra. Use Download on website on a game, or Search website in the source menu, to browse the original site inside Retra. Supported GB, GBC, GBA, NDS, ZIP, IPS, UPS and BPS downloads are imported into Library. Patches require your own compatible base ROM.

Official games come from the No-Intro release lists in libretro-database, with available box art from libretro-thumbnails. Roms Games entries open a title search, so availability depends on the website. Catalogs refresh weekly; the in-app website search can find newer entries. Files are not re-hosted, and commercial downloads are not labeled as openly licensed.

These files are generated by `tools/extension-repo/build-repo.cjs` in `extensions/` on `main` and refreshed weekly. Do not edit them by hand.
