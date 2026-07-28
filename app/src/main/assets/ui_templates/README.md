# UI templates (Solitaire Cash)

## Bundled

| File | Purpose |
|------|---------|
| `submit.png` | Gold **SUBMIT** button for victory screen template match |

## Detection order

1. Template match (`submit.png`) — primary
2. ML Kit OCR — "Submit" / "Continue"
3. Color heuristic — gold button scan (fallback)

## Improve accuracy (optional)

Crop the real Submit button from a Solitaire Cash win screen and replace
`submit.png` (keep filename). Recommended width: 200–400 px.

Regenerate:

```bash
python scripts/generate_cash_templates.py
```
