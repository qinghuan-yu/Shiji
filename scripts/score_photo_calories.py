"""Compare two versions on the same meals, using numeric results only."""
import csv
import json
import math
import statistics
import sys
from pathlib import Path

COLUMNS = ("meal_id", "reference_kcal", "before_kcal", "after_kcal")


def scores(rows):
    if not rows:
        raise ValueError("No meals")
    ids = set()
    all_errors = {"before": [], "after": []}
    paired = []
    for row in rows:
        meal_id = (row["meal_id"] or "").strip()
        if not meal_id or meal_id in ids:
            raise ValueError(f"Blank or duplicate meal_id: {meal_id!r}")
        ids.add(meal_id)

        def kcal(key, allow_missing=False):
            value = row[key]
            if value is None:
                raise ValueError(f"{meal_id}: missing CSV field {key}")
            if allow_missing and not value.strip():
                return None
            amount = float(value)
            if not math.isfinite(amount) or amount < 0:
                raise ValueError(f"{meal_id}: invalid {key}: {value!r}")
            return amount

        ref = kcal("reference_kcal")
        errors = {}
        for version in all_errors:
            estimate = kcal(f"{version}_kcal", allow_missing=True)
            if estimate is not None:
                errors[version] = estimate - ref
                all_errors[version].append(errors[version])
        if len(errors) == 2:
            paired.append((meal_id, errors["before"], errors["after"]))

    def summary(errors):
        return {
            "n": len(errors),
            "mae_kcal": statistics.fmean(map(abs, errors)) if errors else None,
            "bias_kcal": statistics.fmean(errors) if errors else None,
        }

    return {
        "meals": len(rows),
        "all_available": {
            version: {**summary(errors), "missing": len(rows) - len(errors)}
            for version, errors in all_errors.items()
        },
        "same_meals_only": {
            "before": summary([b for _, b, _ in paired]),
            "after": summary([a for _, _, a in paired]),
            "worst_after": [
                {"meal_id": meal, "before_error_kcal": b, "after_error_kcal": a}
                for meal, b, a in sorted(paired, key=lambda x: -abs(x[2]))[:5]
            ],
        },
    }


def main():
    if len(sys.argv) != 2:
        raise SystemExit(f"Usage: python3 {Path(sys.argv[0]).name} estimates.csv")
    try:
        with open(sys.argv[1], encoding="utf-8-sig", newline="") as file:
            reader = csv.DictReader(file)
            if not set(COLUMNS).issubset(reader.fieldnames or ()):
                raise ValueError(f"Required CSV columns: {', '.join(COLUMNS)}")
            print(json.dumps(scores(list(reader)), ensure_ascii=False, indent=2))
    except (OSError, ValueError) as error:
        raise SystemExit(str(error)) from None


if __name__ == "__main__":
    main()
