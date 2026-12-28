import { BaseApp } from '@zeppos/zml/base-app'

App(
  BaseApp({
    globalData: {},
    onCreate() {
      console.log('Amazfit Cam app created')
    },
    onDestroy() {
      console.log('Amazfit Cam app destroyed')
    }
  })
)
