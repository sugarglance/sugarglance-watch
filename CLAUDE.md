# HARD RULE: never touch the child's phone

The child's phone runs insulin dosing apps. **Never connect to it, adb into it, pair with it, sideload or install anything on it, ship an installer meant for it, or change its settings.** No feature may need anything on the phone. If something can't be done watch-only, say so and drop it.

- Work only on: the watch (adb is fine there), the server, and the development PC.
- Every adb command targets the watch explicitly (`adb -s <watch ip:port>`). Never pair with or connect to any other device on the network.
