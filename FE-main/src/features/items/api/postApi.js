import apiClient from '@/services/apiClient';

export async function getVisiblePosts(page = 1, size = 12, filters = {}) {
  const params = new URLSearchParams({ page: String(page), size: String(size) });
  for (const key of ['keyword', 'categoryId', 'postType', 'location', 'timeRange', 'fromDate', 'toDate']) {
    if (filters[key]) params.set(key, filters[key]);
  }
  const response = await apiClient.get(`/posts?${params}`);
  return response.data;
}

export async function getPostDetail(id) {
  const response = await apiClient.get(`/posts/${encodeURIComponent(id)}`);
  return response.data;
}

export async function requestOfficeHandover(id) {
  return (await apiClient.post(`/posts/${encodeURIComponent(id)}/office-handover`, {})).data;
}

export async function getSmartMatches(id) {
  const response = await apiClient.get(`/posts/${encodeURIComponent(id)}/smart-matches`);
  return response.data;
}

export async function getTextSuggestions(id) {
  const response = await apiClient.get(`/posts/${encodeURIComponent(id)}/text-suggestions`);
  return response.data;
}

export async function getPostCategories() {
  const response = await apiClient.get('/posts/categories');
  return response.data;
}

export async function createLostPost(data, images, originalEntries = []) {
  return createPost('lost', data, images, originalEntries);
}

export async function createFoundPost(data, images, originalEntries = []) {
  return createPost('found', data, images, originalEntries);
}

async function createPost(type, data, images, originalEntries = []) {
  const form = new FormData();
  form.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }));
  images.forEach(file => form.append('images', file));
  if (Array.isArray(originalEntries) && originalEntries.length > 0) {
    const indexes = [];
    originalEntries.forEach(({ index, file }) => {
      if (file) {
        form.append('originalImages', file);
        indexes.push(String(index));
      }
    });
    if (indexes.length > 0) {
      form.append('originalImageIndexes', indexes.join(','));
    }
  }
  const response = await apiClient.upload(`/posts/${type}`, form);
  return response.data;
}

export async function detectSensitiveRegions(file) {
  const form = new FormData();
  form.append('file', file);
  const response = await apiClient.upload('/posts/detect-sensitive', form);
  return response.data;
}

export async function getMyPosts(page = 1, filter = 'ALL', postType = 'ALL', size = 12) {
  return (await apiClient.get(`/posts/mine?${new URLSearchParams({page: String(page), size: String(size), filter, postType})}`)).data;
}

export async function getPostForEdit(id) {
  return (await apiClient.get(`/posts/${encodeURIComponent(id)}/edit`)).data;
}

export async function updatePost(id, data, images) {
  const form = new FormData();
  form.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }));
  images.forEach(file => form.append('images', file));
  return (await apiClient.request(`/posts/${encodeURIComponent(id)}`, { method: 'PUT', body: form })).data;
}

export async function deletePost(id, reason) {
  return apiClient.request(`/posts/${encodeURIComponent(id)}`, {
    method: 'DELETE', body: JSON.stringify({ reason }),
  });
}
