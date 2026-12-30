# Auto Enchanter

A client-side Fabric mod for Minecraft 26.1.2 and 1.21.11. It rolls books at an enchanting table until you have the ones you asked for.

## Install

Needs [Fabric Loader](https://fabricmc.net/use/) 0.20.1 or newer. Put the jar for your game version and the matching [Fabric API](https://modrinth.com/mod/fabric-api) in your `mods` folder.

| Minecraft | Java | Jar |
| --- | --- | --- |
| 26.1.2 | 25 | `versions/26.1.2/build/libs/auto-enchanter-mc26.1.2-1.1.0.jar` |
| 1.21.11 | 21 | `versions/1.21.11/build/libs/auto-enchanter-mc1.21.11-1.1.0.jar` |

Servers do not need the mod, but many forbid automation, so check the rules first.

## Use

1. Carry books, lapis lazuli and some torches. Stand within reach of the table, its bookshelves and (optionally) a grindstone.
2. Open the table. In the panel on the left, click the books you want. Each click lowers the level you accept; right-click clears it.
3. Press **Start**. Press **Stop** to end the run, or Esc to end it at once.

The run stops with a chat message when you have every book, or run out of lapis, books, levels or inventory space. It also stops if you take damage or walk away.

## How it decides

- **Shelves:** it works out the odds for every shelf count and button at your current level, using the game's own enchantment data, and blocks shelves with torches when fewer give better odds.
- **Rolls:** the table's preview is always on the finished book, so if a wanted book is shown, it takes it. Otherwise it rerolls with the button that wastes the fewest levels.
- **Misses:** they go through the grindstone when books, levels or space run out, and at the end. Only books made in that run are touched.

## Books a table can't make

Some books never come from a table: Mending, Swift Sneak, Soul Speed, Frost Walker and Wind Burst, and top levels such as Efficiency V or Sharpness V. Pick one (it turns orange) and the mod lists where to get it: anvil, librarians, trial chambers, chests, fishing and so on. **Start** puts the same list in chat, then rolls any other books you picked.

By default the best level a table can give, such as Efficiency IV, counts as max and is kept, so two can be combined in an anvil.

## Settings

Open **Settings** in the table panel, or edit `config/autoenchanter.json`.

## Build

`gradlew build` makes both jars. `gradlew runClientGameTest` plays through the mod in a real client of each version.

Shared code is in `src`. Only what differs between game versions is in `versions/<version>/src`.
