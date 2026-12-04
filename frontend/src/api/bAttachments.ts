import type { AttachmentReference } from './clue'
import { idList } from './bCommands'

export function photoFiles(files: File[], maximum = 6) {
  if (files.length > maximum) throw new Error('最多选择 ' + maximum + ' 张照片')
  if (files.some(file => !['image/jpeg', 'image/png'].includes(file.type) || file.size === 0)) {
    throw new Error('请选择有效的 JPEG 或 PNG 图片')
  }
  if (files.some(file => file.size > 5 * 1024 * 1024)) throw new Error('单张照片不能超过 5 MB')
  return files
}

export function attachmentIds(text: string, minimum: number, maximum = 6) {
  const ids = idList(text)
  if (ids.length < minimum) throw new Error('请填写至少 ' + minimum + ' 张已上传照片的附件编号')
  if (ids.length > maximum) throw new Error('最多关联 ' + maximum + ' 张照片')
  return ids
}

export function downloadUrl(value: AttachmentReference, origin: string) {
  const path = value.downloadPath
  if (!path.startsWith('/') || /[\\\u0000-\u0020]/u.test(path)) throw new Error('附件服务返回了无效下载路径')
  const url = new URL(path, origin)
  if (url.origin !== new URL(origin).origin || path.startsWith('//')) throw new Error('附件服务返回了无效下载路径')
  return url.href
}
