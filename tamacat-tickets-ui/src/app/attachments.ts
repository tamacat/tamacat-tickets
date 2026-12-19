// Attachments in lists (T-211): links to the preview page and thumbnails of images, as
// Redmine's link_to_attachment and thumbnail_tag.
import { uploadFile } from '../lib/api';
import { url } from '../lib/boot';

export interface ThumbnailSettings {
  enabled: boolean;
  size: number;
}

export interface AttachmentLike {
  id: number;
  filename: string;
  thumbnail?: boolean;
}

/** A file of a wiki page, news, message or document. */
export interface Attachment extends AttachmentLike {
  filesize: number;
  description: string | null;
  author: string | null;
  createdOn: string | null;
}

/** The preview page of an attachment: /attachments/{id}/{filename}. */
export function attachmentPath(a: AttachmentLike): string {
  return url(`/attachments/${a.id}/${encodeURIComponent(a.filename)}`);
}

/** The download of an attachment: /attachments/download/{id}/{filename}. */
export function downloadPath(a: AttachmentLike): string {
  return url(`/attachments/download/${a.id}/${encodeURIComponent(a.filename)}`);
}

/** Uploads the files one after the other; the result goes into the "uploads" of what they are attached to. */
export async function uploadAll(files: File[]): Promise<{ token: string; filename: string }[]> {
  const uploads = [];
  for (const f of files) uploads.push({ token: (await uploadFile(f)).token, filename: f.name });
  return uploads;
}
