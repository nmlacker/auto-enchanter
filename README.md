# Auto Enchanter

A client-side Fabric mod for Minecraft 26.1.2 and 1.21.11. It rolls books at an enchanting table until you have the ones you asked for.

## Install

Needs [Fabric Loader](https://fabricmc.net/use/) 0.20.1 or newer. Download the jar for your game version from the [latest release](https://github.com/nmlacker/auto-enchanter/releases/latest) and put it and the matching [Fabric API](https://modrinth.com/mod/fabric-api) in your `mods` folder.

| Minecraft | Java | File |
| --- | --- | --- |
| 26.1.2 | 25 | `auto-enchanter-mc26.1.2-<version>.jar` |
| 1.21.11 | 21 | `auto-enchanter-mc1.21.11-<version>.jar` |

Servers do not need the mod, but many forbid automation, so check the rules first.

## Use

1. Carry books, lapis lazuli and some torches, and leave an inventory slot free. Stand within reach of the table, its bookshelves and (optionally) a grindstone and an anvil.
2. Open the table and click the Enchanted Book icon next to it.
3. Pick a best-in-slot preset, such as BiS Sword (Smite) or BiS Fishing Rod, or click the books you want. Each click lowers the level you accept; right-click clears it.
4. Press **Start**. Press **Stop** on the table screen to end the run, or Esc to end it at once.

The run stops when you have every book, or run out of lapis, books, levels or inventory space. It also stops if you take damage or walk away. The reason is shown next to the table and in chat.

### Efficiency V and other level Vs

A table can't put these on a book, so the mod does one of two things:

- **Two books:** it rolls two Efficiency IV books and combines them at an anvil within reach. Without an anvil, or without the levels for it, you keep the two books.
- **The tool itself:** put an unenchanted tool, weapon or armor piece in the table's slot before you press Start. The mod rolls that item until it has every goal at once, and clears it at a grindstone after a miss. Some items can't get there: diamond tools never get Efficiency V from a table. The mod tells you when that is the case.

## How it decides

- **Shelves:** it works out the odds for every shelf count and button at your current level, using the game's own enchantment data, and blocks shelves with torches when fewer give better odds.
- **Rolls:** the table's preview is always on the finished book, so if a wanted book is shown, it takes it. Otherwise it rerolls with the button that wastes the fewest levels.
- **Misses:** they go through the grindstone when books, levels or space run out, and at the end. Only books made in that run are touched.

## Books a table can't make

Mending, Swift Sneak, Soul Speed, Frost Walker and Wind Burst never come from a table. Pick one (it turns orange) and the mod lists where to get it: librarians, trial chambers, chests, fishing and so on. **Start** puts the same list in chat, then rolls the other books you picked. Presets include these too.

By default the mod keeps books with an enchantment at its highest level, even ones you did not ask for. It keeps the second-highest level only when a table can't make the highest, such as Efficiency IV, because two of them combine into Efficiency V. Every other book it rolls goes to the grindstone. Books a stopped run could not grind are ground by the next one, until you restart the game.

Before rolling, the mod checks your inventory. It skips wanted books you already carry, shown in green in the menu, and uses an Efficiency IV you already have as one half of Efficiency V. It does not look in chests. Turn off **Count books I have** to roll for another copy.

Slots you lock with Inventory Profiles Next are respected: the mod takes no books or lapis from them.

## Settings

Open **Settings** in the mod's menu, or edit `config/autoenchanter.json`.

## Build

`gradlew build` makes both jars, in `versions/<minecraft version>/build/libs`. `gradlew runClientGameTest` plays through the mod in a real client of each version; `-Pshard=1` and `-Pshard=2` each run half of it, `-Pshard=3` adds network delay and `-Pshard=4` blocks shift-clicks, as some inventory mods do.

Shared code is in `src`. Only what differs between game versions is in `versions/<version>/src`.
