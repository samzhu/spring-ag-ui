#!/usr/bin/env python3
"""列出 Git 工作樹中的專案檔，並檢查本機 Markdown 連結。"""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import unquote


ROOT = Path(__file__).resolve().parent.parent
SECRET_SUFFIXES = {".key", ".pem", ".p12", ".pfx", ".jks", ".keystore"}


def included(path):
	parts = Path(path).parts
	name = parts[-1].lower()
	if ".ds_store" in (part.lower() for part in parts):
		return False
	if any(part.lower() in {"build", ".gradle"} for part in parts):
		return False
	if name == ".env" or name.startswith(".env."):
		return False
	if Path(name).suffix in SECRET_SUFFIXES:
		return False
	if name in {"id_rsa", "id_ed25519", "credentials.json"}:
		return False
	return True


def tracked_paths():
	result = subprocess.run(
		["git", "-C", str(ROOT), "ls-files", "-co", "--exclude-standard", "-z"],
		check=True,
		stdout=subprocess.PIPE,
		stderr=subprocess.PIPE,
	)
	paths = {os.fsdecode(raw) for raw in result.stdout.split(b"\0") if raw}
	return sorted(path for path in paths if included(path) and (ROOT / path).exists())


def unescape_markdown(value):
	return re.sub(r"\\(.)", r"\1", value)


def link_destinations(line):
	"""取得行內連結目標，並保留跳脫字元的語意。"""
	position = 0
	while True:
		start = line.find("](", position)
		if start < 0:
			return
		index = start + 2
		while index < len(line) and line[index].isspace():
			index += 1
		if index < len(line) and line[index] == "<":
			end = index + 1
			while end < len(line) and (line[end] != ">" or line[end - 1] == "\\"):
				end += 1
			if end == len(line):
				position = index + 1
				continue
			destination = line[index + 1:end]
			position = end + 1
			yield unescape_markdown(destination)
			continue
		depth = 0
		end = index
		while end < len(line):
			char = line[end]
			if char == "\\":
				end += 2
				continue
			if char == "(":
				depth += 1
			elif char == ")":
				if depth == 0:
					break
				depth -= 1
			elif char.isspace():
				break
			end += 1
		destination = line[index:end]
		position = max(end + 1, start + 2)
		if destination:
			yield unescape_markdown(destination)


def markdown_links(path):
	links = []
	inside_fence = False
	for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
		if re.match(r"^\s{0,3}(```|~~~)", line):
			inside_fence = not inside_fence
			continue
		if not inside_fence:
			links.extend((line_number, target) for target in link_destinations(line))
	return links


def check_links(paths):
	errors = []
	root = ROOT.resolve()
	path_set = set(paths)
	index_path = ROOT / "docs/README.md"
	if not index_path.is_file():
		return ["缺少 docs/README.md"]

	markdown_files = {}
	for relative in paths:
		if not relative.lower().endswith(".md"):
			continue
		markdown = ROOT / relative
		try:
			markdown.resolve().relative_to(root)
		except ValueError:
			errors.append(f"{relative}: Markdown 檔案的 symlink 超出專案目錄")
			continue
		markdown_files[relative] = markdown_links(markdown)
		for line_number, target in markdown_files[relative]:
			if not target or target.startswith("#") or target.startswith("//"):
				continue
			if re.match(r"^[a-zA-Z][a-zA-Z0-9+.-]*:", target):
				continue
			file_part = unquote(target.split("#", 1)[0].split("?", 1)[0])
			if not file_part:
				continue
			if Path(file_part).is_absolute():
				errors.append(f"{relative}:{line_number}: 連結必須使用相對路徑: {target}")
				continue
			resolved = (markdown.parent / file_part).resolve()
			try:
				resolved.relative_to(root)
			except ValueError:
				errors.append(f"{relative}:{line_number}: 連結超出專案目錄: {target}")
				continue
			if not resolved.exists():
				errors.append(f"{relative}:{line_number}: 找不到連結目標: {target}")

	direct_targets = set()
	if "docs/README.md" in path_set:
		for _, target in markdown_files.get("docs/README.md", []):
			if not target or target.startswith(("#", "//")) or re.match(r"^[a-zA-Z][a-zA-Z0-9+.-]*:", target):
				continue
			file_part = unquote(target.split("#", 1)[0].split("?", 1)[0])
			if file_part:
				resolved = (index_path.parent / file_part).resolve()
				try:
					direct_targets.add(resolved.relative_to(root).as_posix())
				except ValueError:
					pass
	for relative in paths:
		if relative.startswith("docs/") and relative.lower().endswith(".md") and relative != "docs/README.md":
			if relative not in direct_targets:
				errors.append(f"{relative}: 未由 docs/README.md 直接連結")
	return errors


def main():
	parser = argparse.ArgumentParser(description="列出專案檔並檢查 Markdown 本機連結")
	parser.add_argument("--check", action="store_true", help="檢查 Markdown 本機連結及 docs 索引")
	args = parser.parse_args()
	try:
		paths = tracked_paths()
	except (OSError, subprocess.CalledProcessError) as error:
		print(f"無法讀取 Git 檔案清單: {error}", file=sys.stderr)
		return 2
	if not args.check:
		print("\n".join(paths))
		return 0
	errors = check_links(paths)
	if errors:
		print("\n".join(errors), file=sys.stderr)
		return 1
	print(f"檢查通過：{len(paths)} 個索引檔案，Markdown 本機連結有效。")
	return 0


if __name__ == "__main__":
	sys.exit(main())
