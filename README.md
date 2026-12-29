# Hired Worker

A Fabric mod for Minecraft 1.21.1. You build a Worker Station, hire an NPC worker with diamonds, and then tell him what to gather in normal chat. He walks out, collects it, comes back and drops everything in the station.

![Worker](worker.png)

## How it works

- Craft the Worker Station and place it near the resources you want.
- Right-click the station, pick how long you want him for, and hire. 1 diamond = 1 minute.
- Then just type in chat (no slash). He only listens to the player who hired him:
  - `جمع لي 20 خشب تنوب` - collect 20 spruce logs
  - `جمع لي 5 حديد` - collect 5 iron
  - `ارجع` - come back
- English works too: `collect 20 oak wood`, `get me 5 iron`, `come back`.
- Supported resources: oak, birch, spruce, dark oak and iron ore. If you ask for a quantity, he stops when he reaches it, deposits everything and waits for the next order. Without a quantity he keeps going until his time runs out or his inventory is full.
- He searches up to 48 blocks around the station for wood (40 for iron), picks reachable targets, and tells you in chat if he cannot find what you asked for.
- Right-click the station or the worker to open the menu and collect what he stored. Only the owner can collect.

![Station menu](menu.png)

## The whip

![Whip](whip.png)

Craft it from 2 leather and a string, or grab it from the creative inventory. Right-click to crack it. Hit your worker with it and he works faster for 30 seconds. It does not hurt him.

## Install

- Minecraft 1.21.1, Fabric Loader and Fabric API.
- Put the jar in the `mods` folder on the server and on every client that joins. It is not server-only, because of the menu, the block and the worker entity.
- The mod checks this repository for new releases when the game starts and updates itself. If an update downloads, you will see a chat message; restart the game and you are on the new version.

## Debugging

The mod writes a log to `logs/hiredworker.log`: hires, chat orders, targets, stuck events, deposits and errors. If something goes wrong, that file usually says why.

## Building

Source is in `hiredworker-source.zip` in this repository. Java 21, Fabric Loom. `./gradlew build` produces the jar in `build/libs`.

## License

MIT. See [LICENSE](LICENSE).
