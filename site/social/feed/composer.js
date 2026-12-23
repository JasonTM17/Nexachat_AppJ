import { isMediaId } from '../social-media.js';
import { reencodeImageForFeed } from '../social-image-compress.js';

const MAX_IMAGE_BYTES = 4 * 1024 * 1024;
const MAX_VIDEO_BYTES = 25 * 1024 * 1024;
const ACCEPTED_MEDIA_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp', 'video/mp4']);
const STILL_IMAGE_TYPES = new Set(['image/jpeg', 'image/png', 'image/webp']);

function imagePrepareErrorKey(error) {
  const code = error && typeof error === 'object' ? error.code || error.message : '';
  if (code === 'IMAGE_ANIMATED_UNSUPPORTED') return 'mediaAnimatedUnsupported';
  if (code === 'IMAGE_SCRUB_TOO_LARGE') return 'mediaSizeError';
  return 'mediaScrubFailed';
}

function validatePreparedImage(prepared) {
  const candidate = prepared && prepared.file;
  const mime = String(candidate?.type || '').toLowerCase();
  if (!candidate || typeof candidate !== 'object' || !STILL_IMAGE_TYPES.has(mime)) {
    return { ok: false, key: 'mediaScrubFailed' };
  }
  const size = Number(candidate.size);
  if (!Number.isFinite(size) || size <= 0) return { ok: false, key: 'mediaScrubFailed' };
  if (size > MAX_IMAGE_BYTES) return { ok: false, key: 'mediaSizeError' };
  return { ok: true, file: candidate };
}

// A post owns its upload and retry key until either the attachment or caption changes.
// Keep publication separate from feed filters and card rendering.
export function createComposer({
  client, els, env, session, t, setStatus, handleError, videoEnabled, onPublished,
  prepareImage = reencodeImageForFeed,
}) {
  const newDraft = () => ({ id: env.crypto.randomUUID(), submittedBody: null, file: null });
  let postDraft = newDraft();
  if (els.postAudience) {
    els.postAudience.value = 'EVERYONE';
    const field = els.postAudience.closest('.post-audience');
    if (field) field.hidden = false;
  }
  let selectedFile = null;
  let selectedPreviewUrl = null;
  let pendingUpload = null;

  function clear() {
    postDraft = newDraft();
    clearMediaSelection();
    els.postBody.value = '';
    if (els.postAudience) els.postAudience.value = 'EVERYONE';
    setSending(false);
    updatePostCounter();
  }

  function setSending(busy) {
    els.postSubmit.disabled = busy;
    els.postBody.disabled = busy;
    if (els.postAudience) els.postAudience.disabled = busy;
    els.postMedia.disabled = busy;
    els.mediaRemove.disabled = busy;
    els.postSubmit.textContent = t(busy ? 'posting' : 'postButton');
  }

  function updatePostCounter() {
    if (els.postCounter && els.postBody) {
      els.postCounter.textContent = `${els.postBody.value.length}/1000`;
    }
  }

  function formatBytes(size) {
    if (!Number.isFinite(size) || size <= 0) {
      return '';
    }
    if (size < 1024) {
      return `${size} B`;
    }
    if (size < 1024 * 1024) {
      return `${(size / 1024).toFixed(1)} KiB`;
    }
    return `${(size / (1024 * 1024)).toFixed(2)} MiB`;
  }

  function revokeSelectedPreview() {
    if (selectedPreviewUrl) {
      env.URL.revokeObjectURL(selectedPreviewUrl);
      selectedPreviewUrl = null;
    }
    if (els.mediaPreviewThumb) {
      els.mediaPreviewThumb.replaceChildren();
    }
  }

  function updateMediaSelection() {
    const file = els.postMedia.files && els.postMedia.files[0] ? els.postMedia.files[0] : null;
    selectedFile = null;
    pendingUpload = null;
    revokeSelectedPreview();
    els.mediaSelected.hidden = true;
    els.mediaName.textContent = '';
    if (els.mediaSize) {
      els.mediaSize.textContent = '';
    }
    if (!file) {
      return;
    }
    if (!ACCEPTED_MEDIA_TYPES.has(file.type)) {
      els.postMedia.value = '';
      setStatus(els.composerStatus, 'mediaTypeError');
      return;
    }
    const isVideo = file.type === 'video/mp4';
    if (isVideo && !videoEnabled()) {
      els.postMedia.value = '';
      setStatus(els.composerStatus, 'mediaVideoDisabled');
      return;
    }
    if (file.size > (isVideo ? MAX_VIDEO_BYTES : MAX_IMAGE_BYTES)) {
      els.postMedia.value = '';
      setStatus(els.composerStatus, isVideo ? 'videoSizeError' : 'mediaSizeError');
      return;
    }
    selectedFile = file;
    els.mediaName.textContent = file.name || file.type;
    if (els.mediaSize) {
      els.mediaSize.textContent = formatBytes(file.size);
    }
    if (els.mediaPreviewThumb && env.URL && typeof env.URL.createObjectURL === 'function') {
      try {
        selectedPreviewUrl = env.URL.createObjectURL(file);
        if (file.type === 'video/mp4') {
          const vid = env.document.createElement('video');
          vid.src = selectedPreviewUrl;
          vid.muted = true;
          vid.playsInline = true;
          els.mediaPreviewThumb.append(vid);
        } else {
          const img = env.document.createElement('img');
          img.src = selectedPreviewUrl;
          img.alt = '';
          els.mediaPreviewThumb.append(img);
        }
      } catch {
        // Ignore object URL errors in non-browser environments.
      }
    }
    els.mediaSelected.hidden = false;
    setStatus(els.composerStatus, '');
  }

  function clearMediaSelection() {
    selectedFile = null;
    pendingUpload = null;
    revokeSelectedPreview();
    if (els.postMedia) {
      els.postMedia.value = '';
    }
    if (els.mediaSelected) {
      els.mediaSelected.hidden = true;
    }
    if (els.mediaName) {
      els.mediaName.textContent = '';
    }
    if (els.mediaSize) {
      els.mediaSize.textContent = '';
    }
  }

  async function submitPost() {
    if (els.postSubmit.disabled || !session.signedIn()) return;
    const body = els.postBody.value.trim();
    const audience = els.postAudience ? els.postAudience.value : 'EVERYONE';
    if (!['EVERYONE', 'FRIENDS', 'ONLY_ME'].includes(audience)) {
      setStatus(els.composerStatus, 'restrictedFailed');
      return;
    }
    const restricted = audience !== 'EVERYONE';
    const file = selectedFile;
    const fileIsVideo = Boolean(file && file.type === 'video/mp4');
    if (!body && !file) {
      setStatus(els.composerStatus, 'postEmpty');
      els.postBody.focus();
      return;
    }
    if (body.length > 1000) {
      setStatus(els.composerStatus, 'postTooLong');
      els.postBody.focus();
      return;
    }
    if (fileIsVideo && !body) {
      setStatus(els.composerStatus, 'videoNeedsCaption');
      els.postBody.focus();
      return;
    }
    // The post key survives an uncertain retry of the same caption and file;
    // a different audience must never reuse a previous publication.
    if (postDraft.submittedBody !== null && (postDraft.submittedBody !== body
        || postDraft.file !== file || postDraft.audience !== audience)) {
      postDraft = newDraft();
    }
    postDraft.submittedBody = body;
    postDraft.file = file;
    postDraft.audience = audience;
    const epoch = session.epoch();
    let phase = 'upload';
    setSending(true);
    try {
      let asset = null;
      if (file) {
        if (!(pendingUpload && pendingUpload.file === file && pendingUpload.assetId)) {
          setStatus(els.composerStatus, 'uploading', true);
          let uploadFile = file;
          if (!fileIsVideo) {
            let prepared = null;
            try {
              // Feed images are public: always re-encode from decoded pixels so
              // EXIF/GPS/XMP never leaves the browser, even for small files.
              prepared = await prepareImage(file, { maxBytes: MAX_IMAGE_BYTES, doc: env.document });
            } catch (error) {
              if (epoch === session.epoch() && session.signedIn()) {
                setStatus(els.composerStatus, imagePrepareErrorKey(error));
              }
              return;
            }
            if (epoch !== session.epoch() || !session.signedIn()) {
              return;
            }
            const checked = validatePreparedImage(prepared);
            if (!checked.ok) {
              setStatus(els.composerStatus, checked.key);
              return;
            }
            uploadFile = checked.file;
          }
          const form = new env.FormData();
          form.append('file', uploadFile, uploadFile.name || (fileIsVideo ? 'video.mp4' : 'image'));
          const uploaded = await client.request(fileIsVideo ? '/videos' : '/images', {
            method: 'POST',
            body: form,
          });
          if (epoch !== session.epoch() || !session.signedIn()) {
            return;
          }
          const assetId = uploaded && uploaded[fileIsVideo ? 'videoId' : 'imageId'];
          if (!isMediaId(assetId)) {
            throw new Error('Upload response did not contain a media ID');
          }
          // The upload is confirmed: a later publish retry reuses this asset
          // instead of uploading the same bytes again.
          pendingUpload = { file, video: fileIsVideo, assetId };
        }
        asset = pendingUpload;
      }
      phase = 'post';
      setStatus(els.composerStatus, 'posting', true);
      const payload = { body: body || null, clientPostId: postDraft.id };
      if (asset && asset.assetId) {
        if (asset.video) {
          payload.videoId = asset.assetId;
        } else {
          payload.imageId = asset.assetId;
        }
      }
      if (restricted) payload.audience = audience;
      const post = await client.request(restricted ? '/posts/restricted' : '/posts', {
        method: 'POST',
        body: payload,
      });
      if (epoch !== session.epoch() || !session.signedIn()) {
        return;
      }
      postDraft = newDraft();
      els.postBody.value = '';
      if (els.postAudience) els.postAudience.value = 'EVERYONE';
      clearMediaSelection();
      updatePostCounter();
      onPublished(post);
    } catch (error) {
      if (epoch === session.epoch()) {
        const videoRelated = fileIsVideo || Boolean(pendingUpload && pendingUpload.video);
        await handleError(error, phase === 'upload' ? 'uploadFailed' : (restricted ? 'restrictedFailed' : 'postFailed'), els.composerStatus, {
          videoRelated,
          onVideoDisabled: () => {
            clearMediaSelection();
            postDraft = newDraft();
          },
        });
      }
    } finally {
      if (epoch === session.epoch()) setSending(false);
    }
  }

  els.postBody.addEventListener('input', () => {
    updatePostCounter();
    if (els.composerStatus.dataset.statusKey === 'postPublished'
        || els.composerStatus.dataset.statusKey === 'postPublishedFiltered') {
      setStatus(els.composerStatus, '');
    }
  });
  els.postMedia.addEventListener('change', updateMediaSelection);
  els.mediaRemove.addEventListener('click', () => {
    clearMediaSelection();
    setStatus(els.composerStatus, '');
  });
  els.postSubmit.addEventListener('click', () => void submitPost());

  return { clear, updatePostCounter, revokeSelectedPreview };
}
