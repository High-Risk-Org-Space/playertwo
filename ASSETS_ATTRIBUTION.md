# Assets Attribution

| Asset | Source | Author | License | Local path | Replacement plan |
|---|---|---|---|---|---|
| Companion skins (16 palette variants) and menu icons | Generated procedurally by `tools/assets/gen_assets.py` (no third-party or Mojang art) | This project | Original / project-owned | `mc-common/src/main/resources/assets/playertwo/textures/{entity,item}/` | Replace with commissioned character and icon art before release |
| Companion sounds (hurt, death, hum) | Synthesised by `tools/assets/gen_sounds.sh` (ffmpeg tone expressions) | This project | Original / project-owned | `mc-common/src/main/resources/assets/playertwo/sounds/` | Replace with recorded or commissioned audio before release |
| Bundled intent model weights | Trained by `tools/microllm/TrainBundled.java` on this project's own phrasing templates | This project | Original / project-owned | `core/src/main/resources/playertwo/intent.bin.gz` | Retrain as phrasings are added |
