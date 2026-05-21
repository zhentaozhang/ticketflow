import { ID_TYPE } from './constants'

/**
 * 证件类型名称查询
 *
 * 唯一事实来源是 constants.ts 的 ID_TYPE 数组，名称由它推导。
 * 不要另维一份 idTypeMap：两份内容需要人工同步，迟早出现只在一处修的错别字。
 */
const idTypeNameMap: Record<string, string> = ID_TYPE.reduce<Record<string, string>>(
  (acc, item) => {
    acc[String(item.value)] = item.name
    return acc
  },
  {},
)

export function getIdTypeName(idType: string | number): string {
  return idTypeNameMap[String(idType)] ?? '未知证件'
}
