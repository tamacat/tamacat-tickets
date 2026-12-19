// Values in words.
export function fileSize(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

/** number_to_human_size: Bytes, KB, MB, GB with up to 3 significant digits. */
export function humanSize(n: number): string {
  if (n < 1024) return `${n} ${n === 1 ? 'Byte' : 'Bytes'}`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = n / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${Number(v.toPrecision(3))} ${units[i]}`;
}

/** Redmine's position_name of a priority as a level of the row colors. */
export function priorityLevel(positionName: string | undefined): 'lowest' | 'low' | 'high' | 'highest' | null {
  if (!positionName) return null;
  if (positionName === 'lowest' || positionName === 'highest') return positionName;
  return positionName.startsWith('low') ? 'low' : positionName.startsWith('high') ? 'high' : null;
}
