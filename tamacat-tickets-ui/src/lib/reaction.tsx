import { useEffect, useState } from 'react';
import Box from '@cloudscape-design/components/box';
import Button from '@cloudscape-design/components/button';
import Icon from '@cloudscape-design/components/icon';

import { api, errorText } from './api';
import { boot, t } from './boot';

/** The reactions of an issue or a journal for the viewer (T-501). */
export interface Reaction {
  count: number;
  /** the first names, newest first (Redmine shows 10 and "N other users") */
  names: string[];
  /** the viewer's own reaction */
  reactionId: number | null;
  editable: boolean;
}

/** Redmine's tooltip: "A, B and 3 other users". */
function tooltip(r: Reaction): string | undefined {
  if (r.count === 0) return undefined;
  const others = r.count - r.names.length;
  const names = others > 0 ? [...r.names, t('reaction.otherUsers', { count: others })] : r.names;
  return names.length <= 1 ? names.join('') : t('reaction.list', { names: names.slice(0, -1).join(', '), last: names[names.length - 1] });
}

/** Redmine's reaction_button: a thumbs up with the count; pressed again, the reaction is taken back. */
export function ReactionButton(props: { objectType: 'Issue' | 'Journal'; objectId: number; reaction: Reaction; onError: (m: string) => void }) {
  const [r, setR] = useState(props.reaction);
  useEffect(() => setR(props.reaction), [props.reaction]);
  const [busy, setBusy] = useState(false);
  const reacted = r.reactionId != null;
  const toggle = () => {
    setBusy(true);
    const q = `objectType=${props.objectType}&objectId=${props.objectId}`;
    (reacted
      ? api.del<Reaction>(`/api/reactions/${r.reactionId}?${q}`)
      : api.post<Reaction>('/api/reactions', { objectType: props.objectType, objectId: props.objectId }))
      .then(setR)
      .catch((e) => props.onError(errorText(e)))
      .finally(() => setBusy(false));
  };
  const title = tooltip(r);
  if (!r.editable || boot.readOnly) {
    return (
      <span title={title} className="ttkt-reaction">
        <Box variant="span" color="text-body-secondary">
          <Icon name="thumbs-up" /> {r.count > 0 ? r.count : ''}
        </Box>
      </span>
    );
  }
  return (
    <span title={title} className="ttkt-reaction">
      <Button variant="inline-link" iconName={reacted ? 'thumbs-up-filled' : 'thumbs-up'} loading={busy} onClick={toggle}
        ariaLabel={t(reacted ? 'reaction.remove' : 'reaction.add')}>
        {r.count > 0 ? String(r.count) : ''}
      </Button>
    </span>
  );
}
