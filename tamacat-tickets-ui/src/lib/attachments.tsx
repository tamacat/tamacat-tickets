// Attachments in lists (T-211): links to the preview page and thumbnails of images, as
// Redmine's link_to_attachment and thumbnail_tag.
import { url } from './boot';

export interface ThumbnailSettings {
  enabled: boolean;
  size: number;
}

export interface AttachmentLike {
  id: number;
  filename: string;
  thumbnail?: boolean;
}

/** The preview page of an attachment: /attachments/{id}/{filename}. */
export function attachmentPath(a: AttachmentLike): string {
  return url(`/attachments/${a.id}/${encodeURIComponent(a.filename)}`);
}

/** The download of an attachment: /attachments/download/{id}/{filename}. */
export function downloadPath(a: AttachmentLike): string {
  return url(`/attachments/download/${a.id}/${encodeURIComponent(a.filename)}`);
}

/**
 * Redmine's div.thumbnails: each image is fetched at twice the size (sharp on high-density
 * screens) and shown within the thumbnails_size setting, linked to its preview page.
 */
export function Thumbnails(props: { attachments: AttachmentLike[]; settings: ThumbnailSettings | undefined }) {
  const s = props.settings;
  const images = props.attachments.filter((a) => a.thumbnail);
  if (!s || !s.enabled || images.length === 0) return null;
  return (
    <div className="ttkt-thumbnails">
      {images.map((a) => {
        const src = url(`/attachments/thumbnail/${a.id}/${s.size * 2}`);
        return (
          <div key={a.id} className="ttkt-thumbnail" title={a.filename}>
            <a href={attachmentPath(a)}>
              <img src={src} srcSet={`${src} 2x`} alt={a.filename} loading="lazy"
                style={{ maxWidth: `${s.size}px`, maxHeight: `${s.size}px` }} />
            </a>
          </div>
        );
      })}
    </div>
  );
}
