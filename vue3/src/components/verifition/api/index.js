/**
 * 此处可直接引用自己项目封装好的 axios 配合后端联调
 */


import request from "@/utils/request"

// 获取验证图片以及 token
export function reqGet(data) {
	return  request({
        url: '/ticketflow/user/user/captcha/get',
        method: 'post',
        data
    })
}

// 滑动或者点选验证
export function reqCheck(data) {
	return  request({
        url: '/ticketflow/user/user/captcha/verify',
        method: 'post',
        data
    })
}


