// Unified diffs (Redmine::UnifiedDiff) and the lines of text files.

/** The lines of a text as Ruby's each_line shows them: no empty line after the last newline. */
export function linesOf(text: string): string[] {
  const lines = text.split(/\r\n|\n|\r/);
  if (lines.length > 1 && lines[lines.length - 1] === '') lines.pop();
  return lines;
}

export interface DiffLine {
  kind: 'context' | 'del' | 'add' | 'hunk' | 'file';
  text: string;
  oldNo?: number;
  newNo?: number;
}

/** A row of the side by side view: a heading, or the old and the new line. */
export type Pair = { heading: string } | { left?: DiffLine; right?: DiffLine };

/** Parses a unified diff into file headers, hunk headers and numbered lines. */
export function parseDiff(text: string): DiffLine[] {
  const out: DiffLine[] = [];
  let oldNo = 0;
  let newNo = 0;
  let inHunk = false;
  const lines = linesOf(text);
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    const hunk = line.match(/^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@(.*)$/);
    if (hunk) {
      oldNo = Number(hunk[1]);
      newNo = Number(hunk[2]);
      inHunk = true;
      out.push({ kind: 'hunk', text: line });
    } else if (line.startsWith('--- ') && i + 1 < lines.length && lines[i + 1].startsWith('+++ ')) {
      out.push({ kind: 'file', text: `${line.substring(4).replace(/\t.*$/, '')} → ${lines[i + 1].substring(4).replace(/\t.*$/, '')}` });
      i++;
      inHunk = false;
    } else if (inHunk && line.startsWith('-')) {
      out.push({ kind: 'del', text: line.substring(1), oldNo: oldNo++ });
    } else if (inHunk && line.startsWith('+')) {
      out.push({ kind: 'add', text: line.substring(1), newNo: newNo++ });
    } else if (inHunk && (line.startsWith(' ') || line === '')) {
      out.push({ kind: 'context', text: line.substring(1), oldNo: oldNo++, newNo: newNo++ });
    } else if (inHunk && line.startsWith('\\')) {
      out.push({ kind: 'context', text: line });
    } else {
      inHunk = false;
      out.push({ kind: 'file', text: line });
    }
  }
  return out;
}

/** Side by side: a block of removed lines next to the block of added lines that follows it. */
export function pairs(lines: DiffLine[]): Pair[] {
  const rows: Pair[] = [];
  let i = 0;
  while (i < lines.length) {
    const l = lines[i];
    if (l.kind === 'file' || l.kind === 'hunk') {
      rows.push({ heading: l.text });
      i++;
    } else if (l.kind === 'context') {
      rows.push({ left: l, right: l });
      i++;
    } else {
      const dels: DiffLine[] = [];
      const adds: DiffLine[] = [];
      while (i < lines.length && lines[i].kind === 'del') dels.push(lines[i++]);
      while (i < lines.length && lines[i].kind === 'add') adds.push(lines[i++]);
      for (let k = 0; k < Math.max(dels.length, adds.length); k++) rows.push({ left: dels[k], right: adds[k] });
    }
  }
  return rows;
}
