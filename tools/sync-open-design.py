#!/usr/bin/env python3
"""Regenerate coder/src/main/assets/od from a checkout of Open Design.

Usage: python3 tools/sync-open-design.py PATH_TO_OPEN_DESIGN

Only entries whose origin licence is known are listed below. Open Design is Apache-2.0; the packages
it derived from other projects keep that project's licence, which `origin` names. The source commit is
written to catalogue.json. Logos and image files are never copied.
"""
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "coder/src/main/assets/od"

ORIGINS = {
    "open-design": "Open Design (Apache-2.0)",
    "awesome-design-md": "VoltAgent/awesome-design-md (MIT) via Open Design",
    "awesome-design-skills": "bergside/awesome-design-skills (MIT) via Open Design",
    "kami": "tw93/kami (MIT) via Open Design",
    "tom-modern": "Tom-Opencart/tom-modern-html-style-rule (MIT) via Open Design",
    "taste-skill": "Leonxlnx/taste-skill (MIT) via Open Design",
}

SYSTEMS = {
    "open-design": ["default", "warm-editorial"],
    "tom-modern": ["tom-modern"],
    "kami": ["kami"],
    "awesome-design-skills": [
        "minimal", "modern", "shadcn", "material", "dashboard", "glassmorphism", "neobrutalism",
    ],
    "awesome-design-md": [
        "linear-app", "vercel", "stripe", "notion", "supabase", "raycast", "cursor", "expo", "resend",
        "posthog", "sentry", "mintlify", "airbnb", "spotify", "figma", "apple", "framer", "claude",
    ],
}

# id: (origin, label, category, what the picker says about it, a first request a person could send as it is).
# The picker's text is ours: the originals are written for an agent and name files a person never sees.
TEMPLATES = {
    "web-prototype": ("open-design", "Web page", "Sites",
        "A complete page for almost anything: landing, marketing or docs. Built from ready-made section layouts.",
        "Build a landing page for a neighbourhood bakery that takes pre-orders for weekend sourdough."),
    "saas-landing": ("open-design", "Product landing", "Sites",
        "A product page with a strong opening, features, customer proof, pricing and one clear call to action.",
        "Build a landing page for a tool that turns meeting recordings into decisions, with pricing."),
    "waitlist-page": ("open-design", "Waitlist", "Sites",
        "A minimal page before a launch: what is coming, an email field and nothing else.",
        "Build a waitlist page for a design tool: minimal, one email field and one call to action."),
    "pricing-page": ("open-design", "Pricing page", "Sites",
        "Plans side by side, a feature comparison table and answers to common questions.",
        "Build a pricing page with three plans, a yearly toggle, a comparison table and an FAQ."),
    "blog-post": ("open-design", "Article", "Sites",
        "A long read with figures, pull quotes, a byline and related posts.",
        "Build a long-form article about how a small team rebuilt its release process."),
    "docs-page": ("open-design", "Documentation", "Sites",
        "Navigation on one side, the article in the middle and its contents on the other side.",
        "Build a documentation page for a payments API: navigation, code samples and a table of contents."),
    "dashboard": ("open-design", "Dashboard", "Apps",
        "A sidebar, key figures, one or two charts and a table. For admin and analytics pages.",
        "Build an analytics dashboard for an online shop with KPIs, a sales chart and recent orders."),
    "kanban-board": ("open-design", "Kanban board", "Apps",
        "Task columns with cards, assignees, swimlanes and a filter bar.",
        "Build a working kanban board for a five-person team, with cards that move between columns."),
    "mobile-app": ("open-design", "Mobile app screen", "Apps",
        "One app screen shown inside a drawn phone. Good for trying out an app idea.",
        "Build the home screen of a running app with today's plan and weekly progress."),
    "mobile-onboarding": ("open-design", "Mobile onboarding", "Apps",
        "Welcome, benefits and sign in: three app screens in drawn phones, side by side.",
        "Build a three-screen onboarding for a meditation app: welcome, benefits and sign in."),
    "gamified-app": ("open-design", "Gamified app", "Apps",
        "Three app screens with quests, experience points and a level bar, on a dark stage.",
        "Build a habit app with daily quests, XP and a streak counter that works."),
    "contact-widget": ("open-design", "Contact widget", "Apps",
        "A floating chat button that opens a greeting, contact links and a message field.",
        "Build a floating contact widget with a short form and clear success and error states."),
    "simple-deck": ("open-design", "Slide deck", "Slides and posters",
        "Full-screen slides to swipe through, with figures, quotes and a page counter. Opens in any browser.",
        "Build an eight-slide pitch deck for an app that helps neighbours share tools: problem, idea, how it works, next step."),
    "kami-deck": ("kami", "Paper slides", "Slides and posters",
        "Slides that look printed: parchment background, ink-blue accent and one serif weight. Good for a talk.",
        "Build a ten-slide talk about how sourdough bread rises, for people who have never baked."),
    "magazine-poster": ("open-design", "Magazine poster", "Slides and posters",
        "A page torn from a Sunday paper: an oversized headline, two columns and six numbered sections.",
        "Design a newspaper-style poster that argues for walking to work, in six numbered sections."),
    "motion-frames": ("open-design", "Motion title", "Motion and 3D",
        "One full-screen animated scene that loops: turning type, a drawn globe and drifting labels.",
        "Design a looping animated title for a travel podcast, with type that turns around a drawn globe."),
    "webgl-experience": ("open-design", "Live 3D scene", "Motion and 3D",
        "A full-screen scene drawn live by the graphics chip, with a title on top. It reacts to touch.",
        "Build a full-screen WebGL scene of slow ocean waves at dusk that follow my finger, with a short title."),
    "web-prototype-taste-editorial": ("taste-skill", "Editorial page", "Styles",
        "Warm and quiet: serif headlines, hairline borders, pale accents and a lot of white space.",
        "Build an editorial homepage for an independent architecture studio."),
    "web-prototype-taste-soft": ("taste-skill", "Soft premium page", "Styles",
        "Silver and cream, layered cards, large round corners and gentle spring motion.",
        "Build a calm, premium product page for a pair of wireless headphones."),
    "web-prototype-taste-brutalist": ("taste-skill", "Brutalist page", "Styles",
        "Swiss print: newsprint background, huge black type, thin grid lines and a hazard-red accent.",
        "Build a brutalist event page for a two-day typography conference."),
    "kami-landing": ("kami", "Paper one-pager", "Styles",
        "Reads like a printed white paper: parchment background, ink-blue accent and one serif weight.",
        "Build a print-like one-pager for an indie studio that ships a soundscape app for focus."),
}

CRAFT = [
    "accessibility-baseline", "animation-discipline", "anti-ai-slop", "color", "form-validation",
    "laws-of-ux", "rtl-and-bidi", "state-coverage", "typography", "typography-hierarchy",
    "typography-hierarchy-editorial",
]

SWATCHES = ["bg", "surface", "fg", "muted", "accent"]
SIDE_FILES = re.compile(r"^(assets|references)/[\w./-]+\.(html|md|css|js)$")


def token(css: str, name: str, depth: int = 0) -> str | None:
    """The first literal value of --name, following var() aliases."""
    found = re.search(rf"--{re.escape(name)}\s*:\s*([^;]+);", css)
    if not found or depth > 5:
        return None
    value = found[1].strip()
    alias = re.fullmatch(r"var\(--([\w-]+)(?:,.*)?\)", value)
    return token(css, alias[1], depth + 1) if alias else value


def hex_colour(value: str | None) -> str | None:
    if not value:
        return None
    if re.fullmatch(r"#[0-9a-fA-F]{6}", value):
        return value.lower()
    if re.fullmatch(r"#[0-9a-fA-F]{3}", value):
        return "#" + "".join(c * 2 for c in value[1:]).lower()
    return None


def description(text: str) -> str:
    """The second quoted line under the title of a DESIGN.md."""
    quoted = [line[1:].strip() for line in text.splitlines()[:16] if line.startswith(">")]
    quoted = [line for line in quoted if line and not line.startswith("Category:")]
    return re.sub(r"[*`]", "", " ".join(quoted[:3])).strip()


def craft_slugs(text: str) -> list[str]:
    head = text.split("---", 2)[1]
    found = re.search(r"craft:\s*\n\s+requires:\s*\[([^\]]*)\]", head)
    wanted = [slug.strip() for slug in found[1].split(",")] if found else []
    return [slug for slug in wanted if slug in CRAFT] or ["anti-ai-slop"]


def write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text.replace("\r\n", "\n"), encoding="utf-8")


def main() -> None:
    source = Path(sys.argv[1])
    commit = subprocess.run(
        ["git", "-C", str(source), "rev-parse", "HEAD"], capture_output=True, text=True, check=True,
    ).stdout.strip()
    # The template pictures are made by template-covers.cjs, which has to run again after this.
    for old in OUT.iterdir() if OUT.is_dir() else []:
        if old.name != "covers":
            shutil.rmtree(old) if old.is_dir() else old.unlink()

    systems = []
    for origin, slugs in SYSTEMS.items():
        for slug in slugs:
            folder = source / "design-systems" / slug
            manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
            design = (folder / "DESIGN.md").read_text(encoding="utf-8")
            css = (folder / "tokens.css").read_text(encoding="utf-8")
            rules = re.sub(r"/\*.*?\*/", "", css, flags=re.S)
            write(OUT / "systems" / slug / "DESIGN.md", design)
            write(OUT / "systems" / slug / "tokens.css", css)
            swatches = [colour for name in SWATCHES if (colour := hex_colour(token(rules, name)))]
            systems.append({
                "id": slug, "name": manifest["name"], "category": manifest["category"],
                "description": description(design), "swatches": swatches, "origin": ORIGINS[origin],
            })

    templates = []
    for slug, (origin, label, category, about, starter) in TEMPLATES.items():
        folder = source / "design-templates" / slug
        skill = (folder / "SKILL.md").read_text(encoding="utf-8")
        files = sorted(
            path for item in folder.rglob("*")
            if item.is_file() and SIDE_FILES.match(path := item.relative_to(folder).as_posix())
        )
        for path in ["SKILL.md", "example.html", *files]:
            write(OUT / "templates" / slug / path, (folder / path).read_text(encoding="utf-8"))
        templates.append({
            "id": slug, "name": label, "category": category, "description": about,
            "starter": starter, "craft": craft_slugs(skill), "files": files, "origin": ORIGINS[origin],
        })

    for slug in CRAFT:
        write(OUT / "craft" / f"{slug}.md", (source / "craft" / f"{slug}.md").read_text(encoding="utf-8"))

    catalogue = {
        "source": "https://github.com/nexu-io/open-design", "commit": commit,
        "systems": systems, "templates": templates, "craft": CRAFT,
    }
    write(OUT / "catalogue.json", json.dumps(catalogue, indent=1, ensure_ascii=False) + "\n")
    print(f"{len(systems)} design systems, {len(templates)} templates, {len(CRAFT)} craft guides from {commit[:12]}")


if __name__ == "__main__":
    main()
