# Card templates (Solitaire Cash)

Bundled Cash-style templates ship in this folder (52 faces + `BACK.png`) at **210×300**.

Style: cream face, top-left rank+suit, large jumbo center rank, purple patterned back.

OpenCV matching uses fused **full-card + top-left corner** scores plus a red/black
suit filter (`TemplateBank`).

## Files

| File | Meaning |
|------|---------|
| `AH.png` … `KH.png` | Hearts |
| `AD.png` … `KD.png` | Diamonds |
| `AC.png` … `KC.png` | Clubs |
| `AS.png` … `KS.png` | Spades |
| `BACK.png` | Face-down back |

Ranks: `A`, `2`–`10`, `J`, `Q`, `K` · Suits: `H` `D` `C` `S`

## Improve accuracy (recommended)

For max match scores on your exact Cash version/skin, replace these PNGs with
**tight crops from your device screenshots** (same filenames), then rebuild the APK.
Device crops typically push face-up accuracy to ≥95%.

Regenerate bundled Cash-style set:

```bash
python3 -m venv .venv-templates
.venv-templates/bin/pip install Pillow
.venv-templates/bin/python scripts/generate_cash_templates.py
```
