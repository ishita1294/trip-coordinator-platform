import { apiFetch } from './authenticatedApi.js';
export async function readResponse(response, fallback) {
  const text = await response.text();
  let data;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    if (response.ok) throw new Error('The server returned an invalid JSON response.');
    throw new Error(text || fallback);
  }
  if (!response.ok) {
    const failure = new Error(data?.detail || data?.message || data?.error ||
      (typeof data === 'string' ? data : fallback));
    failure.code = data?.code;
    // The whole reply, so a screen can use extra facts it carries (such as the dates a trip must cover).
    failure.problem = data;
    failure.status = response.status;
    throw failure;
  }
  return data;
}

// Match the configured backend storage provider explicitly; an upload failure must never select another route.
export async function uploadDocument(baseUrl, file) {
  const provider = import.meta.env.VITE_DOCUMENT_STORAGE_PROVIDER || 's3';
  if (provider === 'local') {
    const body = new FormData();
    body.append('file', file);
    // Let the browser set the multipart boundary. apiFetch supplies authentication.
    return readResponse(await apiFetch(baseUrl, { method: 'POST', body }), 'Unable to upload document.');
  }
  if (provider !== 's3') throw new Error('Document upload storage is not configured correctly.');
  const initiation = await requestUploadUrl(baseUrl, file.name, file.type, file.size);
  await uploadToS3(initiation.uploadUrl, file, file.type);
  return completeUpload(baseUrl, initiation.storageKey);
}

async function requestUploadUrl(baseUrl, fileName, contentType, size) {
  return readResponse(await apiFetch(`${baseUrl}/upload-url`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ fileName, contentType, size }),
  }), 'Unable to initiate document upload.');
}

async function uploadToS3(uploadUrl, file, contentType) {
  const response = await fetch(uploadUrl, {
    method: 'PUT', headers: { 'Content-Type': contentType }, body: file,
  });
  if (!response.ok) {
    throw new Error(`Direct S3 upload failed (${response.status}).`);
  }
}

async function completeUpload(baseUrl, storageKey) {
  return readResponse(await apiFetch(`${baseUrl}/complete-upload`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ storageKey }),
  }), 'Unable to complete document upload.');
}

export async function getBookingState(baseUrl,documentId){
  return readResponse(await apiFetch(`${baseUrl}/${documentId}/booking-state`),'Unable to refresh booking state.');
}
export async function acceptLifecycleReview(baseUrl,documentId,reviewId,extractionId,version){
  return readResponse(await apiFetch(`${baseUrl}/${documentId}/correction-reviews/${reviewId}/accept-lifecycle`,{
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({extractionId,version}),
  }),'Unable to accept lifecycle clarification.');
}
