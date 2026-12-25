package main

import (
	"context"
	"fmt"
	"log"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/getlantern/radiance/backend"
	"github.com/getlantern/radiance/ipc"
	"github.com/getlantern/radiance/vpn"
)

func main() {
	socks := "127.0.0.1:1084"
	dataDir := "lantern-data"
	args := os.Args[1:]
	for i := 0; i < len(args)-1; i++ {
		if args[i] == "-socks" { socks = args[i+1] }
		if args[i] == "-dir" { dataDir = args[i+1] }
	}
	os.MkdirAll(dataDir, 0700)
	os.Setenv("RADIANCE_SOCKS_ADDRESS", socks)
	if os.Getenv("RADIANCE_VERSION") == "" { os.Setenv("RADIANCE_VERSION", "11.0.1") }
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	be, err := backend.NewLocalBackend(ctx, backend.Options{
		DataDir: dataDir,
		LogDir: filepath.Join(dataDir, "logs"),
		Locale: "en",
		LogLevel: "info",
		PlatformInterface: nil,
		PreserveTelemetryConsent: true,
		ResetTelemetryConsentOnce: true,
		EnvOverrides: map[string]string{"RADIANCE_VERSION": "11.0.1", "RADIANCE_SOCKS_ADDRESS": socks},
	})
	if err != nil { log.Fatalf("NewLocalBackend failed: %v", err) }
	defer be.Close()

	go be.Start()
	client := ipc.NewLoopbackClient(be)
	go func() {
		time.Sleep(4 * time.Second)
		if err := client.ConnectVPN(ctx, vpn.AutoSelectTag); err != nil {
			log.Printf("ConnectVPN attempt 1: %v", err)
			for i := 0; i < 4; i++ {
				time.Sleep(6 * time.Second)
				if err2 := client.ConnectVPN(ctx, vpn.AutoSelectTag); err2 == nil { break }
			}
		}
	}()

	go func() {
		for {
			st, err := client.VPNStatus(ctx)
			if err == nil && st == vpn.Connected {
				fmt.Printf("LANTERN_READY socks=%s\n", socks)
			}
			time.Sleep(10 * time.Second)
		}
	}()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGTERM, syscall.SIGINT)
	<-sig
	cancel()
}
