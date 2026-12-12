# Python imports these by fully-qualified name or calls methods on passed objects.
-keep class moe.baas.aio.ProfileStore { public static *; }
-keep class moe.baas.aio.ManagedMode { public static *; }
-keep class moe.baas.aio.CompanionCommandException { public *; }
-keep class moe.baas.aio.CompanionFrame { public *; }
-keep class moe.baas.aio.CompanionBridge { public *; }
-keep class moe.baas.aio.TaskGate { public *; }
-keep class moe.baas.aio.WorkflowOcr { public *; }

# Separate entry created by Shizuku.
-keep class moe.baas.aio.SocketBroker { public <init>(); }

# capture_bridge.cpp directly resolves this constructor via JNI.
-keep class moe.baas.aio.companion.NativeFrame {
    public <init>(byte[],int,int,long,long,double,double);
}
