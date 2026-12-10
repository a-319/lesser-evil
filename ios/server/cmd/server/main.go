// Command server runs the iPhone side of lesser.evil next to NanoMDM. See ios/README.md.
package main

import (
	"context"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/a-319/lesser-evil/ios/server/api"
	"github.com/a-319/lesser-evil/ios/server/engine"
	"github.com/a-319/lesser-evil/ios/server/mdm"
	"github.com/a-319/lesser-evil/ios/server/texts"
)

func env(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func required(name string) string {
	v := os.Getenv(name)
	if v == "" {
		log.Fatalf("%s must be set", name)
	}
	return v
}

func main() {
	publicURL := strings.TrimSuffix(required("PUBLIC_URL"), "/")
	nano := &mdm.Client{BaseURL: env("NANOMDM_URL", "http://nanomdm:9000"), APIKey: required("NANOMDM_API_KEY")}
	e, err := engine.Open(env("STATE_FILE", "/data/state.json"), nano)
	if err != nil {
		log.Fatal(err)
	}
	e.PublicURL = publicURL
	t, err := texts.Load()
	if err != nil {
		log.Fatal(err)
	}
	srv := api.New(api.Config{
		PublicURL:     publicURL,
		SCEPChallenge: required("SCEP_CHALLENGE"),
		WebhookKey:    os.Getenv("WEBHOOK_HMAC_KEY"),
		NanoMDM:       nano,
	}, e, t)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	// Timers, schedules and anything that did not go through are dealt with every few seconds
	go func() {
		tick := time.NewTicker(10 * time.Second)
		defer tick.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-tick.C:
				e.Tick()
			}
		}
	}()

	server := &http.Server{
		Addr:              env("LISTEN", ":8080"),
		Handler:           srv.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()
	log.Printf("listening on %s, public address %s", server.Addr, publicURL)
	if err := server.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatal(err)
	}
}
