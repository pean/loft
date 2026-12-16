package triage

import (
	"reflect"
	"testing"
)

func TestFilterLabels(t *testing.T) {
	got := filterLabels([]string{"inbox", "Work", "unread", "category_promotions", "receipts", "snoozed", "", "flagged"})
	if !reflect.DeepEqual(got, []string{"receipts", "Work"}) {
		t.Errorf("labels = %v", got)
	}
}

func TestMoveTags(t *testing.T) {
	if tags, err := MoveTags("Receipts"); err != nil || !reflect.DeepEqual(tags, []string{"-inbox", "+Receipts"}) {
		t.Errorf("MoveTags = %v %v", tags, err)
	}
	if tags, err := MoveTags("Kids School"); err != nil || tags[1] != "+Kids School" {
		t.Errorf("labels with spaces: %v %v", tags, err)
	}
	if _, err := MoveTags("  "); err == nil {
		t.Error("empty label accepted")
	}
}
