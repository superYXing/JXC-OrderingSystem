Component({ properties: { retry: { type: Boolean, value: true } }, methods: { onRetry() { this.triggerEvent('retry') } } })
